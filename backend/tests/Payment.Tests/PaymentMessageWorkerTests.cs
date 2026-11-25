using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.FileProviders;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging.Abstractions;
using Payment.Persistence;
using RabbitMQ.Client;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;

namespace Payment.Tests;

/// <summary>
/// Leader-owned proof for C-W08 F-01: worker reconnect budget is episodic, not lifetime.
/// Uses real RabbitMQ with bounded deterministic fault injection (rabbitmqctl stop_app /
/// start_app drops transport without container restart/port churn) and real PostgreSQL
/// handler. Pre-repair code faults on the 3rd spaced outage (lifetime attempt counter);
/// fixed code recovers each episode.
/// </summary>
public sealed class PaymentMessageWorkerTests(PaymentFixture database) : IClassFixture<PaymentFixture>
{
    private sealed class TestEnvironment : IHostEnvironment
    {
        public string EnvironmentName { get; set; } = Environments.Development;
        public string ApplicationName { get; set; } = "Payment.Tests";
        public string ContentRootPath { get; set; } = AppContext.BaseDirectory;
        public IFileProvider ContentRootFileProvider { get; set; } = new NullFileProvider();
    }

    private static readonly TestEnvironment Environment = new();
    private static (string Host, int Port, string User, string Pass) ParseBroker(string connectionString)
    {
        var uri = new Uri(connectionString);
        var userInfo = uri.UserInfo.Split(':');
        return (uri.Host, uri.Port, userInfo[0], userInfo.Length > 1 ? userInfo[1] : "guest");
    }

    private static async Task PublishAuthorizeAsync(string brokerConnectionString, string key, Guid trip, CancellationToken token)
    {
        var factory = new ConnectionFactory { Uri = new Uri(brokerConnectionString), AutomaticRecoveryEnabled = false };
        await using var connection = await factory.CreateConnectionAsync(token);
        await using (var setup = await connection.CreateChannelAsync(cancellationToken: token))
            await RabbitTopologyV1.DeclareAsync(setup, token);
        await using var publisher = await ConfirmedPublisher.CreateAsync(connection, cancellationToken: token);
        var message = new MessageEnvelopeV1<PaymentMessage>(Guid.NewGuid(), "AuthorizePayment", 1, DateTimeOffset.UtcNow,
            "flow", null, trip.ToString("D"), 1, new PaymentMessage(trip, key, 1000, "USD"));
        var outcome = await publisher.PublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", message, token);
        Assert.Equal(PublishOutcome.Confirmed, outcome);
    }

    private static async Task WaitForOperationAsync(PaymentRepository repo, string key, TimeSpan timeout)
    {
        using var cts = new CancellationTokenSource(timeout);
        while (!cts.IsCancellationRequested)
        {
            if (await repo.GetAsync(key, cts.Token) is not null)
                return;
            await Task.Delay(250, cts.Token);
        }
        Assert.Fail($"Timed out waiting for operation {key} to be handled.");
    }

    private static async Task BrokerOutageAsync(Testcontainers.RabbitMq.RabbitMqContainer broker, CancellationToken token)
    {
        // Drop all transport without restarting the container (port mapping stable).
        await broker.ExecAsync(new[] { "rabbitmqctl", "stop_app" }, token);
        await Task.Delay(TimeSpan.FromSeconds(6), token);
        await broker.ExecAsync(new[] { "rabbitmqctl", "start_app" }, token);
        // Worker 10s reconnect delay + broker ready; polling below bounds the wait.
        await Task.Delay(TimeSpan.FromSeconds(8), token);
    }

    [Fact]
    public async Task Worker_recovers_across_three_spaced_broker_outages()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var brokerConnectionString = broker.GetConnectionString();
        var (host, port, user, pass) = ParseBroker(brokerConnectionString);

        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Messaging:Host"] = host,
            ["Messaging:Port"] = port.ToString(),
            ["Messaging:Username"] = user,
            ["Messaging:Password"] = pass,
        }).Build();

        var repo = new PaymentRepository(database.Source);
        var handler = new PaymentMessageHandler(repo);
        var worker = new PaymentMessageWorker(config, Environment, handler, new PaymentOutbox(database.Source), NullLogger<PaymentMessageWorker>.Instance);

        using var cts = new CancellationTokenSource(TimeSpan.FromMinutes(4));
        await worker.StartAsync(cts.Token);

        try
        {
            // Initial startup must succeed.
            var firstKey = Guid.NewGuid().ToString("N");
            await PublishAuthorizeAsync(brokerConnectionString, firstKey, Guid.NewGuid(), cts.Token);
            await WaitForOperationAsync(repo, firstKey, TimeSpan.FromSeconds(45));
            Assert.True(worker.IsReady);

            // Three independent outages, each separated by successful operation.
            for (var outage = 1; outage <= 3; outage++)
            {
                await BrokerOutageAsync(broker, cts.Token);

                var key = Guid.NewGuid().ToString("N");
                await PublishAuthorizeAsync(brokerConnectionString, key, Guid.NewGuid(), cts.Token);
                await WaitForOperationAsync(repo, key, TimeSpan.FromSeconds(45));
            }
        }
        finally
        {
            cts.Cancel();
            await worker.StopAsync(CancellationToken.None);
        }
    }

    [Fact]
    public async Task Worker_cancellation_exits_cleanly()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        var (host, port, user, pass) = ParseBroker(broker.GetConnectionString());
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Messaging:Host"] = host,
            ["Messaging:Port"] = port.ToString(),
            ["Messaging:Username"] = user,
            ["Messaging:Password"] = pass,
        }).Build();
        var repo = new PaymentRepository(database.Source);
        var worker = new PaymentMessageWorker(config, Environment, new PaymentMessageHandler(repo), new PaymentOutbox(database.Source), NullLogger<PaymentMessageWorker>.Instance);
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        await worker.StartAsync(cts.Token);
        await Task.Delay(TimeSpan.FromSeconds(3), CancellationToken.None);
        cts.Cancel();
        await worker.StopAsync(CancellationToken.None);
    }

    private sealed class RecordingLogger : Microsoft.Extensions.Logging.ILogger<PaymentMessageWorker>
    {
        public readonly List<(Microsoft.Extensions.Logging.LogLevel Level, string Message)> Entries = new();
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
        public bool IsEnabled(Microsoft.Extensions.Logging.LogLevel logLevel) => true;
        public void Log<TState>(Microsoft.Extensions.Logging.LogLevel logLevel, Microsoft.Extensions.Logging.EventId eventId,
            TState state, Exception? exception, Func<TState, Exception?, string> formatter)
        {
            lock (Entries) Entries.Add((logLevel, formatter(state, exception)));
        }
    }

    [Fact]
    public async Task Sustained_unrecoverable_outage_faults_observably_after_bounded_retries()
    {
        // Closed port on localhost fails fast (connection refused, no DNS delay).
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Messaging:Host"] = "127.0.0.1",
            ["Messaging:Port"] = "1",
            ["Messaging:Username"] = "guest",
            ["Messaging:Password"] = "guest",
        }).Build();
        var repo = new PaymentRepository(database.Source);
        var logger = new RecordingLogger();
        var worker = new PaymentMessageWorker(config, Environment, new PaymentMessageHandler(repo), new PaymentOutbox(database.Source), logger);
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(60));
        await worker.StartAsync(cts.Token);
        // 3 consecutive failures: warn, warn, critical+fault. 10s delays => ~20s + connect time.
        await Task.Delay(TimeSpan.FromSeconds(30), CancellationToken.None);
        cts.Cancel();
        await worker.StopAsync(CancellationToken.None);

        List<(Microsoft.Extensions.Logging.LogLevel Level, string Message)> entries;
        lock (logger.Entries) entries = logger.Entries.ToList();
        var warnings = entries.Count(e => e.Level == Microsoft.Extensions.Logging.LogLevel.Warning);
        var criticals = entries.Count(e => e.Level == Microsoft.Extensions.Logging.LogLevel.Critical);
        Assert.Equal(2, warnings);
        Assert.Equal(1, criticals);
        Assert.Contains(entries, e => e.Level == Microsoft.Extensions.Logging.LogLevel.Critical && e.Message.Contains("unrecoverable"));
    }
}
