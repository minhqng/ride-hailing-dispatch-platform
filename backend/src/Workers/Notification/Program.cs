using Npgsql;
using Notification;
using RideHailing.Security;
using System.Security.Claims;

var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton<NotificationStore>();
var notificationConnectionString = builder.Configuration.GetConnectionString("Notification")
    ?? Environment.GetEnvironmentVariable("NOTIFICATION_DB_CONNECTION_STRING");
if (string.IsNullOrWhiteSpace(notificationConnectionString) && builder.Configuration["Database:Host"] is { } databaseHost)
{
    // Quote individual values through Npgsql; passwords may contain ; or quotes.
    notificationConnectionString = new NpgsqlConnectionStringBuilder
    {
        Host = databaseHost,
        Database = builder.Configuration["Database:Name"] ?? throw new InvalidOperationException("Database name is required."),
        Username = builder.Configuration["Database:Username"] ?? throw new InvalidOperationException("Database user is required."),
        Password = builder.Configuration["Database:Password"] ?? throw new InvalidOperationException("Database password is required.")
    }.ConnectionString;
}
if (!string.IsNullOrWhiteSpace(notificationConnectionString))
{
    builder.Services.AddSingleton(NpgsqlDataSource.Create(notificationConnectionString));
    builder.Services.AddSingleton<NotificationRepository>();
    builder.Services.AddSingleton<NotificationPipeline>();
    builder.Services.AddHostedService<NotificationDatabaseInitializer>();
}
else if (!builder.Environment.IsDevelopment() && !builder.Environment.IsEnvironment("Testing"))
{
    throw new InvalidOperationException("A Notification-owned database connection is required outside Development/Testing.");
}
builder.Services.AddSingleton(serviceProvider => new NotificationDeliveryRecorder(
    serviceProvider.GetRequiredService<NotificationStore>(),
    serviceProvider.GetService<NotificationRepository>()));
builder.Services.AddHostedService<Worker>();

var registrationEnabled = builder.Configuration.GetValue<bool>("Registration:Enabled");
if (registrationEnabled) {
    if (string.IsNullOrWhiteSpace(notificationConnectionString)) throw new InvalidOperationException("Registration requires durable storage.");
    builder.Services.AddRideBearer(builder.Configuration["Auth:Issuer"] ?? throw new InvalidOperationException("Issuer required."),
        builder.Configuration["Auth:Audience"] ?? throw new InvalidOperationException("Audience required."),
        builder.Configuration["Auth:SigningKey"] ?? throw new InvalidOperationException("Signing key required."));
}
if (builder.Configuration.GetValue<bool>("Messaging:Enabled")) {
    if (string.IsNullOrWhiteSpace(notificationConnectionString)) throw new InvalidOperationException("Messaging requires durable storage.");
    var project = builder.Configuration["Fcm:ProjectId"] ?? throw new InvalidOperationException("FCM project required.");
    var tokenFile = builder.Configuration["Fcm:AccessTokenFile"] ?? throw new InvalidOperationException("FCM OAuth token file required.");
    // Deployment supplies a short-lived OAuth token via an atomically rotated secret file.
    // Read on every send; credentials never enter delivery records, responses or logs.
    builder.Services.AddSingleton<INotificationSender>(_ => new FcmSender(
        new HttpClient { Timeout = TimeSpan.FromSeconds(10) }, project, ct => File.ReadAllTextAsync(tokenFile, ct)));
    builder.Services.AddHostedService<NotificationMessageWorker>();
}
var app = builder.Build();
app.MapGet("/health/live", () => Results.Ok(new { status = "live" }));
if (registrationEnabled) {
    app.UseAuthentication(); app.UseAuthorization();
    var devices = app.MapGroup("/notifications/installations").RequireAuthorization(policy =>
        policy.RequireAuthenticatedUser().RequireRole("Rider", "Driver"));
    devices.MapPut("/{installation:guid}", async Task<IResult> (Guid installation, DeviceRegistration request,
        ClaimsPrincipal user, NotificationPipeline pipeline, CancellationToken ct) => {
        try {
            var accepted = await pipeline.RegisterAsync(user.FindFirst("sub")!.Value, installation, request.Token, ct);
            return accepted ? Results.NoContent() : Results.Conflict(new { code = "REGISTRATION_CONFLICT" });
        } catch (ArgumentException) { return Results.BadRequest(new { code = "INVALID_REGISTRATION" }); }
    });
    devices.MapDelete("/{installation:guid}", async (Guid installation, ClaimsPrincipal user, NotificationPipeline pipeline, CancellationToken ct) => {
        await pipeline.UnregisterAsync(user.FindFirst("sub")!.Value, installation, ct);
        return Results.NoContent();
    });
}
app.Run();

public sealed record DeviceRegistration(string Token);
public partial class Program { }
