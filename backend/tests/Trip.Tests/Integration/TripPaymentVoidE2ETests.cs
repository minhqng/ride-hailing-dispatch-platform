extern alias PaymentSvc;

using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.FileProviders;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging.Abstractions;
using Npgsql;
using PaymentSvc::Payment;
using PaymentSvc::Payment.Persistence;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;
using Testcontainers.RabbitMq;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

// DEC-W10-PAYMENT-VOID: one cross-service proof over the real broker.
// Real Trip and Payment PostgreSQL, real RabbitMQ, production Trip worker and
// Payment worker/handler, production schema/routing, and a Production
// (Testing-schema) Payment HTTP host with no /dev surface. The Payment worker
// is the production class started with a Development broker environment only
// because the local broker is plaintext; no business behavior is replaced.
[CollectionDefinition(Name)]
public sealed class TripPaymentVoidE2ECollection : ICollectionFixture<TripPaymentVoidE2EFixture>
{
    public const string Name = "trip-payment-void-e2e";
}

public sealed class TripPaymentVoidE2EFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _tripPostgres = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("trip_void_e2e").WithUsername("trip_void_app").WithPassword("trip-void-test-only")
        .Build();
    private readonly PostgreSqlContainer _paymentPostgres = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("payment_void_e2e").WithUsername("payment_void_app").WithPassword("payment-void-test-only")
        .Build();
    private readonly RabbitMqContainer _broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();

    private IConnection _connection = null!;
    private ConfirmedPublisher _publisher = null!;
    private PaymentMessageWorker _paymentWorker = null!;
    private CancellationTokenSource _workerStop = null!;

    public string TripConnectionString { get; private set; } = "";
    public string PaymentConnectionString { get; private set; } = "";
    public WebApplicationFactory<Program> TripHost { get; private set; } = null!;
    public WebApplicationFactory<PaymentSvc::Program> PaymentHost { get; private set; } = null!;
    public HttpClient TripClient { get; private set; } = null!;
    public HttpClient PaymentClient { get; private set; } = null!;
    public NpgsqlDataSource TripDataSource { get; private set; } = null!;
    public NpgsqlDataSource PaymentDataSource { get; private set; } = null!;

    public async Task InitializeAsync()
    {
        await Task.WhenAll(_tripPostgres.StartAsync(), _paymentPostgres.StartAsync(), _broker.StartAsync());
        TripConnectionString = _tripPostgres.GetConnectionString();
        PaymentConnectionString = _paymentPostgres.GetConnectionString();
        TripDataSource = NpgsqlDataSource.Create(TripConnectionString);
        PaymentDataSource = NpgsqlDataSource.Create(PaymentConnectionString);
        await ApplyPaymentSchemaAsync();

        var brokerUri = new Uri(_broker.GetConnectionString());
        var credentials = brokerUri.UserInfo.Split(':');

        var tripFactory = new TripApiFactory();
        TripHost = tripFactory.CreateHostWithDatabase(TripConnectionString)
            .WithWebHostBuilder(builder =>
            {
                builder.UseEnvironment("Development");
                builder.UseSetting("ConnectionStrings:TripDatabase", TripConnectionString);
                builder.UseSetting("Cleanup:Enabled", "true");
                builder.UseSetting("Cleanup:PollIntervalSeconds", "3600");
                builder.UseSetting("Messaging:Enabled", "true");
                builder.UseSetting("Messaging:Host", brokerUri.Host);
                builder.UseSetting("Messaging:Port", brokerUri.Port.ToString());
                builder.UseSetting("Messaging:Username", Uri.UnescapeDataString(credentials[0]));
                builder.UseSetting("Messaging:Password", Uri.UnescapeDataString(credentials[1]));
                builder.UseSetting("Messaging:VirtualHost", "/");
            });
        TripClient = TripHost.CreateClient();
        await WaitHealthyAsync(TripClient, "trip", TimeSpan.FromSeconds(60));

        // Production HTTP host: the Development-only /dev surface is absent.
        // The owned schema is applied explicitly because the production
        // initializer intentionally skips auto-migration.
        PaymentHost = new WebApplicationFactory<PaymentSvc::Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Production");
            builder.UseSetting("ConnectionStrings:Payment", PaymentConnectionString);
        });
        PaymentClient = PaymentHost.CreateClient();
        await WaitHealthyAsync(PaymentClient, "payment", TimeSpan.FromSeconds(60));

        var factory = new ConnectionFactory
        {
            Uri = new Uri(_broker.GetConnectionString()),
            AutomaticRecoveryEnabled = false
        };
        _connection = await factory.CreateConnectionAsync();
        await using (var channel = await _connection.CreateChannelAsync(cancellationToken: default))
            await RabbitTopologyV1.DeclareAsync(channel);
        _publisher = await ConfirmedPublisher.CreateAsync(_connection);

        var workerConfig = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Messaging:Host"] = brokerUri.Host,
            ["Messaging:Port"] = brokerUri.Port.ToString(),
            ["Messaging:Username"] = Uri.UnescapeDataString(credentials[0]),
            ["Messaging:Password"] = Uri.UnescapeDataString(credentials[1]),
            ["Messaging:VirtualHost"] = "/"
        }).Build();
        var repository = PaymentHost.Services.GetRequiredService<PaymentRepository>();
        _paymentWorker = new PaymentMessageWorker(workerConfig, new DevelopmentWorkerEnvironment(),
            new PaymentMessageHandler(repository),
            new PaymentOutbox(PaymentHost.Services.GetRequiredService<NpgsqlDataSource>()),
            NullLogger<PaymentMessageWorker>.Instance);
        _workerStop = new CancellationTokenSource();
        await _paymentWorker.StartAsync(_workerStop.Token);
    }

    private async Task ApplyPaymentSchemaAsync()
    {
        await using var connection = await PaymentDataSource.OpenConnectionAsync();
        await using var command = new NpgsqlCommand(
            await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "payment-schema.sql")), connection);
        await command.ExecuteNonQueryAsync();
    }

    public async Task<PublishOutcome> PublishAsync<T>(string exchange, string routingKey,
        MessageEnvelopeV1<T> message)
    {
        Assert.NotNull(_publisher);
        return await _publisher.PublishAsync(exchange, routingKey, message);
    }

    public async Task DisposeAsync()
    {
        if (_paymentWorker is not null)
        {
            _workerStop.Cancel();
            await _paymentWorker.StopAsync(CancellationToken.None);
            _paymentWorker.Dispose();
            _workerStop.Dispose();
        }
        if (_publisher is not null) await _publisher.DisposeAsync();
        if (_connection is not null) await _connection.DisposeAsync();
        PaymentClient?.Dispose();
        TripClient?.Dispose();
        if (PaymentHost is not null) await PaymentHost.DisposeAsync();
        if (TripHost is not null) await TripHost.DisposeAsync();
        PaymentDataSource?.Dispose();
        TripDataSource?.Dispose();
        await _broker.DisposeAsync();
        await _tripPostgres.DisposeAsync();
        await _paymentPostgres.DisposeAsync();
    }

    private static async Task WaitHealthyAsync(HttpClient client, string service, TimeSpan timeout)
    {
        using var deadline = new CancellationTokenSource(timeout);
        try
        {
            while (true)
            {
                using var response = await client.GetAsync("/health/ready", deadline.Token);
                if (response.IsSuccessStatusCode) return;
                await Task.Delay(100, deadline.Token);
            }
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested)
        {
            throw new TimeoutException($"{service} host did not become ready.");
        }
    }

    private sealed class DevelopmentWorkerEnvironment : IHostEnvironment
    {
        public string EnvironmentName { get; set; } = Environments.Development;
        public string ApplicationName { get; set; } = "Trip.Tests";
        public string ContentRootPath { get; set; } = AppContext.BaseDirectory;
        public IFileProvider ContentRootFileProvider { get; set; } = new NullFileProvider();
    }
}

[Collection(TripPaymentVoidE2ECollection.Name)]
public sealed class TripPaymentVoidE2ETests
{
    private const long AmountMinor = 185000;
    private const string Currency = "VND";
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

    private readonly TripPaymentVoidE2EFixture _e2e;
    private DbContextOptions<TripDbContext> TripOptions => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(_e2e.TripConnectionString).Options;

    public TripPaymentVoidE2ETests(TripPaymentVoidE2EFixture e2e) => _e2e = e2e;

    [Fact]
    public async Task Production_void_roundtrip_is_durable_broker_confirmed_and_replay_safe()
    {
        using var cts = new CancellationTokenSource(TimeSpan.FromMinutes(3));
        var (tripId, riderId) = await SeedTripAsync(cts.Token);
        var driverId = "void-e2e-driver-" + Guid.NewGuid().ToString("N")[..8];
        var reservationId = Guid.NewGuid();
        const int round = 0;

        await PublishDriverFactAsync("DriverReserved", tripId, driverId, reservationId, round, 1, cts.Token);
        await PollAsync(ct => TripRowAsync(tripId, ct),
            row => row is { State: "DRIVER_RESERVED", Version: 2 }, "DriverReserved applied", cts.Token);
        await PublishDriverFactAsync("DriverAccepted", tripId, driverId, reservationId, round, 2, cts.Token);

        var ready = await PollAsync(ct => TripRowAsync(tripId, ct),
            row => row is { State: "READY_TO_START", Version: 4 }, "authorize roundtrip to READY_TO_START", cts.Token)
            ?? throw new InvalidOperationException("Trip row missing before authorization.");
        var authorizationKey = ready.PaymentOperationKey
            ?? throw new InvalidOperationException("Authorized trip has no payment operation key.");
        var voidKey = TripWorkflow.VoidOperationKey(authorizationKey);
        Assert.Equal($"trip:{tripId:N}:authorize:v1", authorizationKey);

        var authorize = await PollAsync(ct => PaymentOperationsAsync(tripId, ct),
            rows => rows.Count == 1 && rows[0].State == "Authorized", "durable authorize effect", cts.Token);
        Assert.Equal("Authorize", authorize[0].OperationType);
        Assert.Equal(authorizationKey, authorize[0].OperationKey);
        Assert.Equal(Fingerprint(tripId, "Authorize", AmountMinor, Currency, null), authorize[0].RequestFingerprint);

        // Authorized Rider cancellation. Saga exists, so the void intent is
        // minted only after the exact release is conclusive.
        var current = await TripRowAsync(tripId, cts.Token)
            ?? throw new InvalidOperationException("Trip row missing before cancellation.");
        using (var cancel = await CancelAsync(tripId, riderId, current.Version, cts.Token))
            Assert.Equal(System.Net.HttpStatusCode.OK, cancel.StatusCode);
        await PollAsync(ct => CleanupRowsAsync(tripId, ct),
            rows => rows.Count == 1 && rows[0] is { Kind: "ReleaseReservation", ConfirmedAt: null },
            "durable release intent", cts.Token);

        await PublishDriverFactAsync("DriverReservationReleased", tripId, driverId, reservationId, round, 3, cts.Token);

        var compensated = await PollAsync(ct => SagaRowAsync(tripId, ct),
            row => row is { Status: "COMPENSATED", CurrentStep: "CANCELLED" }, "Saga compensation", cts.Token)
            ?? throw new InvalidOperationException("Compensated Saga row missing.");
        Assert.Equal(voidKey, compensated.VoidKey);
        Assert.NotNull(compensated.VoidOperationId);

        var payments = await PaymentOperationsAsync(tripId, cts.Token);
        Assert.Equal(2, payments.Count);
        var voidOperation = Assert.Single(payments, x => x.OperationType == "Void");
        Assert.Equal(voidKey, voidOperation.OperationKey);
        Assert.Equal(authorizationKey, voidOperation.AuthorizationOperationKey);
        Assert.Equal("Voided", voidOperation.State);
        Assert.Equal(Fingerprint(tripId, "Void", AmountMinor, Currency, authorizationKey), voidOperation.RequestFingerprint);
        Assert.NotNull(voidOperation.ProviderEffectId);
        Assert.Equal(compensated.VoidOperationId, voidOperation.OperationId);

        var events = await PaymentEventsAsync(voidOperation.OperationId, cts.Token);
        var voided = Assert.Single(events);
        Assert.Equal("PaymentVoided", voided.MessageType);
        Assert.NotNull(voided.SentAt);
        Assert.True(voided.PublishAttempts >= 1);
        using (var payload = JsonDocument.Parse(voided.Payload))
        {
            Assert.Equal(voidKey, payload.RootElement.GetProperty("operationKey").GetString());
            Assert.Equal("VOIDED", payload.RootElement.GetProperty("paymentStatus").GetString());
            Assert.Equal(tripId, payload.RootElement.GetProperty("tripId").GetGuid());
        }

        var cleanup = await CleanupRowsAsync(tripId, cts.Token);
        Assert.Equal(2, cleanup.Count);
        Assert.Contains(cleanup, x => x.Kind == "ReleaseReservation" && x.Identity == reservationId.ToString("D") && x.ConfirmedAt is not null);
        Assert.Contains(cleanup, x => x.Kind == "VoidAuthorization" && x.Identity == authorizationKey && x.ConfirmedAt is not null);

        var outbox = await OutboxRowsAsync(tripId, cts.Token);
        Assert.DoesNotContain(outbox, x => x.MessageType == "ReleaseDriver" || x.RoutingKey == "driver.release");
        Assert.DoesNotContain(outbox, x => x.MessageType == "PaymentVoided");
        var voidCommand = Assert.Single(outbox, x => x.MessageType == "VoidPayment");
        Assert.Equal("payment.VoidPayment", voidCommand.RoutingKey);
        Assert.Equal("PUBLISHED", voidCommand.Status);
        Assert.NotNull(voidCommand.PublishedAt);

        var receipts = await ReceiptsAsync(tripId, cts.Token);
        Assert.Contains(receipts, x => x.MessageId == voided.MessageId &&
            x.MessageType == "PaymentVoided" && x.Outcome == "Applied");
        Assert.Contains(receipts, x => x.MessageType == "PaymentAuthorized" && x.Outcome == "Applied");
        var cancelledTrip = await TripRowAsync(tripId, cts.Token)
            ?? throw new InvalidOperationException("Trip row missing after compensation.");
        Assert.Equal("CANCELLED", cancelledTrip.State);

        // Lost-confirmation/redelivery with a NEW transport id but the SAME
        // canonical Payment operation identity. The new processed_messages row
        // is a durable consumer-progress oracle: waiting for it proves this
        // delivery was actually handled, so the unchanged effect count is not
        // a race against an unprocessed replay. Same-MessageId dedup remains
        // covered by PaymentInboxTests.
        var replayMessageId = Guid.NewGuid();
        Assert.Null(await ProcessedPaymentCommandKeyAsync(replayMessageId, cts.Token));
        var replayEnvelope = new MessageEnvelopeV1<JsonElement>(replayMessageId, "VoidPayment", 1,
            DateTimeOffset.UtcNow, "void-e2e", voidCommand.MessageId.ToString("D"), tripId.ToString("D"),
            voidCommand.AggregateVersion, JsonSerializer.Deserialize<JsonElement>(voidCommand.Payload));
        Assert.Equal(PublishOutcome.Confirmed, await _e2e.PublishAsync(
            RabbitTopologyV1.CommandsExchange, "payment.VoidPayment", replayEnvelope));
        await PollAsync(ct => ProcessedPaymentCommandKeyAsync(replayMessageId, ct),
            key => key == voidKey, "replayed VoidPayment consumer receipt", cts.Token);

        var afterReplayPayments = await PaymentOperationsAsync(tripId, cts.Token);
        Assert.Equal(2, afterReplayPayments.Count);
        Assert.Equal("Voided", afterReplayPayments.Single(x => x.OperationType == "Void").State);
        var afterReplayEvents = await PaymentEventsAsync(voidOperation.OperationId, cts.Token);
        Assert.Single(afterReplayEvents);
        var afterReplaySaga = await SagaRowAsync(tripId, cts.Token);
        Assert.Equal(compensated.StepVersion, afterReplaySaga!.StepVersion);
        Assert.Equal("COMPENSATED", afterReplaySaga.Status);
        Assert.Single(await ReceiptsAsync(tripId, cts.Token), x => x.MessageId == voided.MessageId);

        // A duplicate canonical event with a NEW transport id is still a
        // StaleNoOp (observable receipt) and cannot re-run compensation.
        var duplicateEventId = Guid.NewGuid();
        var duplicatePayload = JsonNode.Parse(voided.Payload)!.AsObject();
        duplicatePayload["messageId"] = duplicateEventId;
        duplicatePayload["occurredAt"] = DateTimeOffset.UtcNow;
        var duplicateEnvelope = new MessageEnvelopeV1<JsonElement>(duplicateEventId, "PaymentVoided", 1,
            DateTimeOffset.UtcNow, "void-e2e", voided.MessageId.ToString("D"),
            voidOperation.OperationId.ToString("D"), null,
            JsonSerializer.SerializeToElement(duplicatePayload, Web));
        Assert.Equal(PublishOutcome.Confirmed, await _e2e.PublishAsync(
            RabbitTopologyV1.EventsExchange, "payment.PaymentVoided", duplicateEnvelope));
        await PollAsync(ct => ReceiptsAsync(tripId, ct),
            rows => rows.Any(x => x.MessageId == duplicateEventId && x.Outcome == "StaleNoOp"),
            "duplicate PaymentVoided receipt", cts.Token);

        Assert.Equal(compensated.StepVersion, (await SagaRowAsync(tripId, cts.Token))!.StepVersion);
        Assert.Equal(2, (await PaymentOperationsAsync(tripId, cts.Token)).Count);
        Assert.Single(await PaymentEventsAsync(voidOperation.OperationId, cts.Token));
        Assert.Equal(2, (await CleanupRowsAsync(tripId, cts.Token)).Count(x => x.ConfirmedAt is not null));

        // No Development-only Void transport was registered or exposed.
        Assert.Null(_e2e.TripHost.Services.GetService<IPaymentVoidAuthority>());
        Assert.Null(_e2e.TripHost.Services.GetService<HttpPaymentVoidAuthority>());
        using var devSurface = await _e2e.PaymentClient.GetAsync("/dev/payment/operations", cts.Token);
        Assert.Equal(System.Net.HttpStatusCode.NotFound, devSurface.StatusCode);
    }

    [Fact]
    public async Task Payment_host_runs_without_the_development_void_surface()
    {
        Assert.Equal("Production", _e2e.PaymentHost.Services.GetRequiredService<IHostEnvironment>().EnvironmentName);
        using var response = await _e2e.PaymentClient.GetAsync("/dev/payment/operations");
        Assert.Equal(System.Net.HttpStatusCode.NotFound, response.StatusCode);
        using var post = await _e2e.PaymentClient.PostAsJsonAsync("/dev/payment/operations/key",
            new { tripId = Guid.NewGuid(), operationType = "Void", amountMinor = 1, currency = "VND", mode = "Success" });
        Assert.Equal(System.Net.HttpStatusCode.NotFound, post.StatusCode);
    }

    private async Task<(Guid TripId, string RiderId)> SeedTripAsync(CancellationToken ct)
    {
        await using var db = new TripDbContext(TripOptions);
        await db.Database.MigrateAsync(ct);
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "void-e2e-rider-" + Guid.NewGuid().ToString("N")[..8],
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(AmountMinor, Currency, "v1", now), now);
        await new TripRepository(db).AddAsync(trip, ct);
        // Seed-only noise control: the create notification has no consumer in
        // this fixture and must not crowd the payment relay's due set.
        await db.Outbox.Where(x => x.AggregateId == trip.TripId)
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.NextAttemptAt, DateTime.UtcNow.AddDays(1)), ct);
        return (trip.TripId, trip.RiderId);
    }

    private async Task PublishDriverFactAsync(string type, Guid tripId, string driverId,
        Guid reservationId, int round, long version, CancellationToken ct)
    {
        var fact = new TripIntegrationFact(tripId, round, driverId, reservationId,
            OperationId: type == "DriverAccepted" ? Guid.NewGuid() : null);
        var envelope = new MessageEnvelopeV1<JsonElement>(Guid.NewGuid(), type, 1, DateTimeOffset.UtcNow,
            "void-e2e", null, driverId, version, JsonSerializer.SerializeToElement(fact, Web));
        var routingKey = type switch
        {
            "DriverReserved" => "driver.reserved",
            "DriverAccepted" => "driver.accepted",
            "DriverReservationReleased" => "driver.reservation.released",
            _ => throw new ArgumentOutOfRangeException(nameof(type))
        };
        Assert.Equal(PublishOutcome.Confirmed, await _e2e.PublishAsync(
            RabbitTopologyV1.EventsExchange, routingKey, envelope));
        ct.ThrowIfCancellationRequested();
    }

    private async Task<HttpResponseMessage> CancelAsync(Guid tripId, string riderId, long version, CancellationToken ct)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, $"/rides/{tripId}/cancel")
        {
            Content = JsonContent.Create(new { expectedVersion = version })
        };
        request.Headers.Add("X-Test-Sub", riderId);
        request.Headers.Add("X-Test-Role", "Rider");
        return await _e2e.TripClient.SendAsync(request, ct);
    }

    private static string Fingerprint(Guid tripId, string type, long amountMinor, string currency,
        string? authorizationOperationKey) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(
        $"{tripId:D}|{type}|{amountMinor}|{currency.ToUpperInvariant()}|{authorizationOperationKey}")));

    private static async Task<T> PollAsync<T>(Func<CancellationToken, Task<T>> read,
        Func<T, bool> complete, string description, CancellationToken ct)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(TimeSpan.FromSeconds(90));
        try
        {
            while (true)
            {
                var value = await read(deadline.Token);
                if (complete(value)) return value;
                await Task.Delay(100, deadline.Token);
            }
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested && !ct.IsCancellationRequested)
        {
            throw new TimeoutException($"Timed out waiting for {description}.");
        }
    }

    private async Task<TripDbRow?> TripRowAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.TripDataSource.CreateCommand(
            "SELECT state, version, assigned_driver_id, reservation_id, payment_operation_key FROM trips WHERE trip_id=@trip");
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new TripDbRow(reader.GetString(0), reader.GetInt64(1),
                reader.IsDBNull(2) ? null : reader.GetString(2),
                reader.IsDBNull(3) ? null : reader.GetGuid(3),
                reader.IsDBNull(4) ? null : reader.GetString(4))
            : null;
    }

    private async Task<SagaDbRow?> SagaRowAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.TripDataSource.CreateCommand(
            """SELECT "Status", "CurrentStep", "VoidKey", "VoidOperationId", "StepVersion" FROM trip_sagas WHERE "TripId"=@trip""");
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new SagaDbRow(reader.GetString(0), reader.GetString(1),
                reader.IsDBNull(2) ? null : reader.GetString(2),
                reader.IsDBNull(3) ? null : reader.GetGuid(3), reader.GetInt64(4))
            : null;
    }

    private async Task<List<CleanupDbRow>> CleanupRowsAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.TripDataSource.CreateCommand(
            """SELECT "Kind", "Identity", "ConfirmedAt" FROM trip_cleanup_intents WHERE "TripId"=@trip ORDER BY "Kind" """);
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<CleanupDbRow>();
        while (await reader.ReadAsync(ct))
            rows.Add(new(reader.GetString(0), reader.GetString(1),
                reader.IsDBNull(2) ? null : reader.GetDateTime(2)));
        return rows;
    }

    private async Task<List<OutboxDbRow>> OutboxRowsAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.TripDataSource.CreateCommand(
            """SELECT "MessageId", "MessageType", "RoutingKey", "Status", "PublishedAt", "OccurredAt", "AggregateVersion", "Payload" FROM trip_outbox WHERE "AggregateId"=@trip""");
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<OutboxDbRow>();
        while (await reader.ReadAsync(ct))
            rows.Add(new(reader.GetGuid(0), reader.GetString(1), reader.GetString(2), reader.GetString(3),
                reader.IsDBNull(4) ? null : reader.GetDateTime(4), reader.GetDateTime(5), reader.GetInt64(6), reader.GetString(7)));
        return rows;
    }

    private async Task<string?> ProcessedPaymentCommandKeyAsync(Guid messageId, CancellationToken ct)
    {
        await using var command = _e2e.PaymentDataSource.CreateCommand(
            "SELECT operation_key FROM processed_messages WHERE consumer='payment.commands.v1' AND message_id=@message");
        command.Parameters.AddWithValue("message", messageId);
        return await command.ExecuteScalarAsync(ct) as string;
    }

    private async Task<List<ReceiptDbRow>> ReceiptsAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.TripDataSource.CreateCommand(
            """SELECT "MessageId", "MessageType", "Outcome" FROM trip_message_receipts WHERE "TripId"=@trip""");
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<ReceiptDbRow>();
        while (await reader.ReadAsync(ct))
            rows.Add(new(reader.GetGuid(0), reader.GetString(1), reader.GetString(2)));
        return rows;
    }

    private async Task<List<PaymentOperationDbRow>> PaymentOperationsAsync(Guid tripId, CancellationToken ct)
    {
        await using var command = _e2e.PaymentDataSource.CreateCommand("""
            SELECT id, operation_key, operation_type, state, authorization_operation_key,
                request_fingerprint, provider_effect_id, attempt_count
            FROM payment_operations WHERE trip_id=@trip ORDER BY created_at
            """);
        command.Parameters.AddWithValue("trip", tripId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<PaymentOperationDbRow>();
        while (await reader.ReadAsync(ct))
            rows.Add(new(reader.GetGuid(0), reader.GetString(1), reader.GetString(2), reader.GetString(3),
                reader.IsDBNull(4) ? null : reader.GetString(4), reader.GetString(5),
                reader.IsDBNull(6) ? null : reader.GetGuid(6), reader.GetInt32(7)));
        return rows;
    }

    private async Task<List<PaymentEventDbRow>> PaymentEventsAsync(Guid operationId, CancellationToken ct)
    {
        await using var command = _e2e.PaymentDataSource.CreateCommand("""
            SELECT message_id, message_type, operation_id, payload::text, created_at, sent_at, publish_attempts
            FROM payment_events WHERE operation_id=@operation ORDER BY created_at
            """);
        command.Parameters.AddWithValue("operation", operationId);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<PaymentEventDbRow>();
        while (await reader.ReadAsync(ct))
            rows.Add(new(reader.GetGuid(0), reader.GetString(1), reader.GetGuid(2), reader.GetString(3),
                reader.GetDateTime(4), reader.IsDBNull(5) ? null : reader.GetDateTime(5), reader.GetInt32(6)));
        return rows;
    }

    private sealed record TripDbRow(string State, long Version, string? DriverId,
        Guid? ReservationId, string? PaymentOperationKey);
    private sealed record SagaDbRow(string Status, string CurrentStep, string? VoidKey,
        Guid? VoidOperationId, long StepVersion);
    private sealed record CleanupDbRow(string Kind, string Identity, DateTime? ConfirmedAt);
    private sealed record OutboxDbRow(Guid MessageId, string MessageType, string RoutingKey,
        string Status, DateTime? PublishedAt, DateTime OccurredAt, long AggregateVersion, string Payload);
    private sealed record ReceiptDbRow(Guid MessageId, string MessageType, string Outcome);
    private sealed record PaymentOperationDbRow(Guid OperationId, string OperationKey,
        string OperationType, string State, string? AuthorizationOperationKey,
        string RequestFingerprint, Guid? ProviderEffectId, int AttemptCount);
    private sealed record PaymentEventDbRow(Guid MessageId, string MessageType, Guid OperationId,
        string Payload, DateTime OccurredAt, DateTime? SentAt, int PublishAttempts);
}
