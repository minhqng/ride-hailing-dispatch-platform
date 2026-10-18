using Microsoft.Extensions.Configuration;
using Dapper;
using Npgsql;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;

namespace Notification.Tests;

public sealed class NotificationPipelineTests : IAsyncLifetime
{
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private NpgsqlDataSource source = null!;
    private NotificationPipeline pipeline = null!;
    public async Task InitializeAsync() {
        await postgres.StartAsync(); source = NpgsqlDataSource.Create(postgres.GetConnectionString());
        await using var c = source.CreateCommand(await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "notification-schema.sql")));
        await c.ExecuteNonQueryAsync(); pipeline = new(source);
    }
    public async Task DisposeAsync() { await source.DisposeAsync(); await postgres.DisposeAsync(); }
    private static MessageEnvelopeV1<NotificationSignal> Message(string account = "rider") {
        var id = Guid.NewGuid(); var trip = Guid.NewGuid().ToString("D");
        return new(id, "NotificationRequested", 1, DateTimeOffset.UtcNow, "flow", null, trip, 1,
            new(id, account, "Trip", trip, "TripChanged"));
    }
    private async Task<int> Count(string sql) { await using var c = source.CreateCommand(sql); return Convert.ToInt32(await c.ExecuteScalarAsync()); }

    [Fact]
    public async Task Auditor_can_read_outcomes_but_cannot_read_tokens_or_mutate_jobs()
    {
        await using var admin = await source.OpenConnectionAsync();
        await admin.ExecuteAsync("CREATE ROLE audit_fixture LOGIN PASSWORD 'audit-fixture'; GRANT USAGE ON SCHEMA public TO audit_fixture; GRANT SELECT ON notification_delivery_audit TO audit_fixture");
        var settings = new NpgsqlConnectionStringBuilder(postgres.GetConnectionString()) { Username = "audit_fixture", Password = "audit-fixture" };
        await using var audit = new NpgsqlConnection(settings.ConnectionString); await audit.OpenAsync();
        Assert.Equal(0, await audit.ExecuteScalarAsync<int>("SELECT count(*) FROM notification_delivery_audit"));
        var deniedRead = await Assert.ThrowsAsync<PostgresException>(() => audit.ExecuteAsync("SELECT token FROM device_registrations"));
        Assert.Equal(PostgresErrorCodes.InsufficientPrivilege, deniedRead.SqlState);
        var deniedWrite = await Assert.ThrowsAsync<PostgresException>(() => audit.ExecuteAsync("UPDATE notification_delivery_audit SET state='Delivered'"));
        Assert.Equal(PostgresErrorCodes.InsufficientPrivilege, deniedWrite.SqlState);
    }

    [Fact]
    public async Task Real_broker_worker_commits_intake_and_delivers_only_safe_signal()
    {
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "device", default);
        await using var broker = new Testcontainers.RabbitMq.RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var uri = new Uri(broker.GetConnectionString());
        var credentials = uri.UserInfo.Split(':');
        var settings = new Microsoft.Extensions.Configuration.ConfigurationBuilder().AddInMemoryCollection(
            new Dictionary<string,string?> {
                ["Messaging:Host"] = uri.Host, ["Messaging:Port"] = uri.Port.ToString(),
                ["Messaging:Username"] = Uri.UnescapeDataString(credentials[0]),
                ["Messaging:Password"] = Uri.UnescapeDataString(credentials[1])
            }).Build();
        await using var connection = await new RabbitMQ.Client.ConnectionFactory { Uri = uri }.CreateConnectionAsync();
        await using (var channel = await connection.CreateChannelAsync()) await RabbitTopologyV1.DeclareAsync(channel);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection);
        var sender = new Sender(SendOutcome.Delivered);
        using var worker = new NotificationMessageWorker(settings, pipeline, sender,
            Microsoft.Extensions.Logging.Abstractions.NullLogger<NotificationMessageWorker>.Instance);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        await worker.StartAsync(deadline.Token);
        try {
            Assert.Equal(PublishOutcome.Confirmed, await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange,
                "notification.requested", Message(), deadline.Token));
            while (await Count("SELECT count(*) FROM notification_jobs WHERE state='Delivered'") != 1)
                await Task.Delay(20, deadline.Token); // wait for the observed durable outcome, not a guessed race window
            Assert.Equal(1, sender.Calls);
        } finally { await worker.StopAsync(CancellationToken.None); }
    }

    [Fact]
    public async Task Duplicate_signal_has_one_delivery_per_owned_device_and_conflict_is_rejected()
    {
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "token-a", default);
        await pipeline.RegisterAsync("other", Guid.NewGuid(), "token-b", default);
        var message = Message();
        await Task.WhenAll(Enumerable.Range(0, 20).Select(_ => pipeline.EnqueueAsync(message, default)));
        Assert.Equal(1, await Count("SELECT count(*) FROM notification_jobs"));
        var error = await Assert.ThrowsAsync<MessageHandlingException>(() => pipeline.EnqueueAsync(
            message with { Payload = message.Payload with { AccountId = "other" } }, default));
        Assert.Equal(FailureClass.DomainConflict, error.Failure);
        var sender = new Sender(SendOutcome.Delivered);
        Assert.True(await pipeline.DeliverOneAsync(sender, default));
        Assert.False(await pipeline.DeliverOneAsync(sender, default));
        Assert.Equal(1, sender.Calls);
        Assert.Equal(1, await Count("SELECT count(*) FROM notification_jobs WHERE state='Delivered'"));
    }

    [Fact]
    public async Task Registration_enforces_owner_token_uniqueness_and_logout()
    {
        var device = Guid.NewGuid();
        Assert.True(await pipeline.RegisterAsync("rider", device, "token-a", default));
        Assert.False(await pipeline.RegisterAsync("other", device, "token-b", default));
        Assert.False(await pipeline.RegisterAsync("other", Guid.NewGuid(), "token-a", default));
        await pipeline.UnregisterAsync("other", device, default);
        Assert.Equal(1, await Count("SELECT count(*) FROM device_registrations WHERE active"));
        await pipeline.EnqueueAsync(Message(), default);
        await pipeline.UnregisterAsync("rider", device, default);
        Assert.True(await pipeline.RegisterAsync("other", device, "token-b", default));
        var sender = new Sender(SendOutcome.Delivered);
        await pipeline.DeliverOneAsync(sender, default);
        Assert.Equal(0, sender.Calls); // old account's job cannot leak to new account
    }

    [Fact]
    public async Task Invalid_old_token_does_not_disable_concurrently_refreshed_token()
    {
        var device = Guid.NewGuid();
        await pipeline.RegisterAsync("rider", device, "old-token", default);
        await pipeline.EnqueueAsync(Message(), default);
        var sender = new Sender(SendOutcome.InvalidToken, async () => {
            Assert.True(await pipeline.RegisterAsync("rider", device, "new-token", default));
        });
        await pipeline.DeliverOneAsync(sender, default);
        Assert.Equal(1, await Count("SELECT count(*) FROM device_registrations WHERE active AND token='new-token'"));
    }

    [Fact]
    public async Task Unregistered_token_is_disabled_and_retry_budget_is_durable()
    {
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "bad-token", default);
        await pipeline.EnqueueAsync(Message(), default);
        await pipeline.DeliverOneAsync(new Sender(SendOutcome.InvalidToken), default);
        Assert.Equal(0, await Count("SELECT count(*) FROM device_registrations WHERE active"));
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "retry-token", default);
        await pipeline.EnqueueAsync(Message(), default);
        var sender = new Sender(SendOutcome.Retryable);
        for (var i = 0; i < 4; i++) {
            await new NotificationPipeline(source).DeliverOneAsync(sender, default);
            await using var c = source.CreateCommand("UPDATE notification_jobs SET next_attempt_at=now()"); await c.ExecuteNonQueryAsync();
        }
        Assert.Equal(4, sender.Calls);
        Assert.Equal(0, await Count("SELECT count(*) FROM notification_jobs WHERE state='Pending'"));
    }

    [Fact]
    public async Task Failure_before_send_rolls_back_job_and_restart_can_deliver()
    {
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "token", default);
        await pipeline.EnqueueAsync(Message(), default);
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.BeforeNotificationSend, TimeSpan.FromSeconds(5));
        var sender = new Sender(SendOutcome.Delivered);
        var delivery = pipeline.DeliverOneAsync(sender, default, faults);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(3)); barrier.Fail();
        await Assert.ThrowsAsync<IOException>(() => delivery);
        Assert.Equal(0, sender.Calls);
        Assert.Equal(1, await Count("SELECT count(*) FROM notification_jobs WHERE state='Pending' AND attempts=0"));
        await new NotificationPipeline(source).DeliverOneAsync(sender, default);
        Assert.Equal(1, sender.Calls);
    }

    private sealed class Sender(SendOutcome outcome, Func<Task>? before = null) : INotificationSender {
        public int Calls { get; private set; }
        public async Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct) {
            Calls++; if (before is not null) await before(); return outcome;
        }
    }
}
