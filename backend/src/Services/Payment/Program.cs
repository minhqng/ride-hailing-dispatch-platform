using OpenTelemetry.Trace;
using OpenTelemetry.Metrics;
using Payment;
using Npgsql;
using Payment.Domain;
using Payment.Persistence;
using RideHailing.Messaging;
using RideHailing.Observability;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddOpenTelemetry()
    .ConfigureResource(resource => ServiceTelemetry.Configure(
        resource, "ride-hailing-payment", builder.Environment.EnvironmentName))
    .WithTracing(traces => {
        traces.AddAspNetCoreInstrumentation().AddHttpClientInstrumentation()
            .AddSource(PaymentTelemetry.Source.Name)
            .AddSource(MessagingTrace.Source.Name);
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"])) traces.AddOtlpExporter();
    }).WithMetrics(metrics => {
        metrics.AddMeter(PaymentTelemetry.Meter.Name, MessagingMetrics.Meter.Name);
        if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"])) metrics.AddOtlpExporter();
    });
var paymentConnectionString = builder.Configuration.GetConnectionString("Payment")
    ?? Environment.GetEnvironmentVariable("PAYMENT_DB_CONNECTION_STRING");
if (string.IsNullOrWhiteSpace(paymentConnectionString) && builder.Configuration["Database:Host"] is { } databaseHost)
{
    // Quote individual values through Npgsql; passwords may contain ; or quotes.
    paymentConnectionString = new NpgsqlConnectionStringBuilder
    {
        Host = databaseHost,
        Database = builder.Configuration["Database:Name"] ?? throw new InvalidOperationException("Database name is required."),
        Username = builder.Configuration["Database:Username"] ?? throw new InvalidOperationException("Database user is required."),
        Password = builder.Configuration["Database:Password"] ?? throw new InvalidOperationException("Database password is required.")
    }.ConnectionString;
}
if (!string.IsNullOrWhiteSpace(paymentConnectionString))
{
    builder.Services.AddSingleton(NpgsqlDataSource.Create(paymentConnectionString));
    builder.Services.AddSingleton<PaymentRepository>();
    builder.Services.AddHostedService<PaymentDatabaseInitializer>();
}
else if (builder.Environment.IsDevelopment() || builder.Environment.IsEnvironment("Testing"))
{
    builder.Services.AddSingleton<PaymentDatabase>();
}
else
{
    throw new InvalidOperationException("A Payment-owned database connection string is required outside Development/Testing.");
}
if (builder.Configuration.GetValue<bool>("Messaging:Enabled"))
{
    if (string.IsNullOrWhiteSpace(paymentConnectionString)) throw new InvalidOperationException("Message handling requires durable Payment storage.");
    builder.Services.AddSingleton<PaymentMessageHandler>();
    builder.Services.AddSingleton<PaymentOutbox>();
    builder.Services.AddSingleton<PaymentMessageWorker>();
    builder.Services.AddHostedService(sp => sp.GetRequiredService<PaymentMessageWorker>());
}
var app = builder.Build();

app.MapGet("/health/live", () => Results.Ok(new { status = "live", service = "payment" }));
app.MapGet("/health/ready", async Task<IResult> (IServiceProvider services, CancellationToken cancellationToken) =>
{
    if (services.GetService<NpgsqlDataSource>() is { } source)
    {
        try
        {
            await using var command = source.CreateCommand("SELECT 1 FROM payment_operations LIMIT 1");
            await command.ExecuteScalarAsync(cancellationToken);
        }
        catch (NpgsqlException) { return Results.StatusCode(StatusCodes.Status503ServiceUnavailable); }
    }
    // Database reachability alone does not prove the command consumer is
    // subscribed. When messaging is enabled, report not-ready until the real
    // worker holds its queue subscription.
    if (builder.Configuration.GetValue<bool>("Messaging:Enabled") &&
        services.GetService<PaymentMessageWorker>() is not { IsReady: true })
        return Results.Json(new { status = "not-ready", service = "payment", reason = "messaging-not-subscribed" },
            statusCode: StatusCodes.Status503ServiceUnavailable);
    return Results.Ok(new { status = "ready", service = "payment" });
});
app.MapGet("/info", () => Results.Ok(new { service = "payment", status = "foundation" }));

if (app.Environment.IsDevelopment())
{
    app.MapPost("/dev/payment/operations/{operationKey}", async Task<IResult> (
        string operationKey, PaymentCommand request, IServiceProvider services,
        CancellationToken cancellationToken) =>
    {
        if (!Enum.TryParse<PaymentProviderMode>(request.Mode?.Replace("_", ""), ignoreCase: true, out var mode) || !Enum.IsDefined(mode))
            return Results.BadRequest(new { code = "INVALID_PROVIDER_MODE" });
        if (!Enum.TryParse<PaymentOperationType>(request.OperationType, ignoreCase: true, out var type) || !Enum.IsDefined(type))
            return Results.BadRequest(new { code = "INVALID_OPERATION_TYPE" });
        try
        {
            var now = DateTimeOffset.UtcNow;
            var delay = TimeSpan.FromMilliseconds(Math.Clamp(request.DelayMilliseconds, 0, 5000));
            PaymentCommandResult result;
            if (services.GetService<PaymentRepository>() is { } repository)
            {
                result = await repository.ExecuteAsync(operationKey, request.TripId, type,
                    request.AmountMinor, request.Currency, mode, now, delay,
                    request.AuthorizationOperationKey, cancellationToken);
            }
            else
            {
                result = services.GetRequiredService<PaymentDatabase>().Execute(operationKey,
                    request.TripId, type, request.AmountMinor, request.Currency, mode, now, delay,
                    request.AuthorizationOperationKey);
            }
            return result.Disposition == PaymentCommandDisposition.Conflict
                ? Results.Conflict(result)
                : result.ErrorCode is "PROVIDER_OUTCOME_UNKNOWN" or "PROVIDER_RESPONSE_LOST"
                    ? Results.Json(result, statusCode: StatusCodes.Status504GatewayTimeout)
                    : result.ErrorCode == "PROVIDER_TRANSIENT_FAILURE"
                        ? Results.Json(result, statusCode: StatusCodes.Status503ServiceUnavailable)
                    : Results.Ok(result);
        }
        catch (ArgumentException exception)
        {
            return Results.BadRequest(new { code = "INVALID_PAYMENT_COMMAND", detail = exception.Message });
        }
        catch (InvalidOperationException exception)
        {
            return Results.Conflict(new { code = "PAYMENT_TRANSITION_CONFLICT", detail = exception.Message });
        }
    }).WithName("DevelopmentPaymentOperation");

    app.MapGet("/dev/payment/operations/{operationKey}/reconcile", async Task<IResult> (
        string operationKey, IServiceProvider services, CancellationToken cancellationToken) =>
    {
        if (services.GetService<PaymentRepository>() is not { } repository)
            return Results.Problem("Reconciliation requires the durable Payment database.", statusCode: 503);
        var result = await repository.ReconcileAsync(operationKey, cancellationToken);
        return result.Outcome == "NOT_FOUND" ? Results.NotFound(result) : Results.Ok(result);
    });

    app.MapPost("/dev/payment/operations/{operationKey}/retry", async Task<IResult> (
        string operationKey, PaymentRetry request, IServiceProvider services, CancellationToken cancellationToken) =>
    {
        if (!Enum.TryParse<PaymentProviderMode>(request.Mode?.Replace("_", ""), true, out var mode) || !Enum.IsDefined(mode))
            return Results.BadRequest(new { code = "INVALID_PROVIDER_MODE" });
        if (services.GetService<PaymentRepository>() is not { } repository)
            return Results.Problem("Retry requires the durable Payment database.", statusCode: 503);
        var result = await repository.RetryAsync(operationKey, mode, cancellationToken);
        return result is null ? Results.NotFound() : Results.Ok(result);
    });

    app.MapGet("/dev/payment/operations", async (IServiceProvider services, CancellationToken cancellationToken) =>
    {
        var operations = services.GetService<PaymentRepository>() is { } repository
            ? await repository.ListAsync(cancellationToken)
            : services.GetRequiredService<PaymentDatabase>().Snapshot();
        return Results.Ok(operations.Select(operation => new
        {
            operation.Id,
            operation.OperationKey,
            operation.TripId,
            operation.OperationType,
            operation.State,
            operation.ProviderEffectOccurred,
            operation.ProviderEffectId,
            operation.ProviderErrorCode
        }));
    });

    app.MapGet("/dev/payment/operations/{operationKey}", async Task<IResult> (
        string operationKey, IServiceProvider services, CancellationToken cancellationToken) =>
    {
        var operation = services.GetService<PaymentRepository>() is { } repository
            ? await repository.GetAsync(operationKey, cancellationToken)
            : services.GetRequiredService<PaymentDatabase>().Snapshot()
                .SingleOrDefault(item => item.OperationKey == operationKey);
        return operation is null
            ? Results.NotFound(new { code = "PAYMENT_OPERATION_NOT_FOUND" })
            : Results.Ok(new
            {
                operation.Id,
                operation.OperationKey,
                operation.TripId,
                operation.OperationType,
                operation.State,
                operation.ProviderEffectOccurred,
                operation.ProviderEffectId,
            operation.ProviderErrorCode
            });
    });
}

app.Run();

public sealed record PaymentRetry(string Mode);

public sealed record PaymentCommand(
    Guid TripId,
    string OperationType,
    long AmountMinor,
    string Currency,
    string Mode,
    string? AuthorizationOperationKey = null,
    int DelayMilliseconds = 0);

// Visible to Payment.Tests for WebApplicationFactory smoke tests.
public partial class Program;
