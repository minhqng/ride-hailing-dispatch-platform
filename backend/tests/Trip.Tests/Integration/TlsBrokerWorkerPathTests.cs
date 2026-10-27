extern alias DriverSvc;
extern alias PaymentSvc;

using System.Net;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using DriverDb = DriverSvc::Driver.Infrastructure.Persistence.DriverDbContext;
using DriverOutbox = DriverSvc::Driver.Infrastructure.Persistence.DriverOutboxRecord;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Npgsql;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;
using DotNet.Testcontainers.Builders;
using DotNet.Testcontainers.Configurations;
using DotNet.Testcontainers.Containers;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

/// <summary>
/// F-03 production proof: the real Trip, Payment and Driver workers are
/// started through their production Program/DI registration against one
/// RabbitMQ broker that requires TLS, uses a non-default virtual host and a
/// test CA. The canonical durable path must complete end to end:
/// DriverAccepted -> Driver outbox -> broker -> Trip Saga -> AuthorizePayment
/// -> Payment worker -> Payment result -> Trip ReadyToStart.
///
/// No connection options are constructed here: every worker builds its
/// factory through the shared production adapter.
/// </summary>
[Collection(TripDatabaseCollection.Name)]
public sealed class TlsBrokerWorkerPathTests(TripPostgresFixture fixture)
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static readonly string ServerName = "rabbitmq.test";

    private sealed record Schema(string Name, string ConnectionString);

    private sealed record TestCertificates(string CaPath, byte[] CaPem, byte[] ServerPem, byte[] ServerKeyPem)
        : IDisposable
    {
        public void Dispose()
        {
            try { File.Delete(CaPath); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
    }

    [Fact]
    public async Task Workers_complete_the_authorized_path_over_tls_and_a_non_default_vhost()
    {
        var id = Guid.NewGuid().ToString("N");
        var vhost = "w10-tls-" + id;
        var brokerUser = "w10_" + id[..8];
        var brokerPassword = Guid.NewGuid().ToString("N");
        using var certificates = CreateCertificates(ServerName);
        var tripSchema = await CreateSchemaAsync("trip_tls_");
        var driverSchema = await CreateSchemaAsync("driver_tls_");
        var paymentSchema = await CreateSchemaAsync("payment_tls_");

        await using var broker = BuildTlsBroker(vhost, brokerUser, brokerPassword, certificates);
        await broker.StartAsync();
        var brokerHost = Environment.GetEnvironmentVariable("RABBIT_TEST_HOST") ?? broker.Hostname;
        var brokerPort = broker.GetMappedPublicPort(5671);

        var (driverId, reservation, tripId) = await SeedReservedTripAsync(tripSchema.ConnectionString);
        await SeedAcceptedDriverFactAsync(driverSchema.ConnectionString, driverId, tripId, reservation);

        var brokerSettings = new Dictionary<string, string?>
        {
            ["Messaging:Host"] = brokerHost,
            ["Messaging:Port"] = brokerPort.ToString(),
            ["Messaging:VirtualHost"] = vhost,
            ["Messaging:Username"] = brokerUser,
            ["Messaging:Password"] = brokerPassword,
            ["Messaging:Tls"] = "true",
            ["Messaging:TlsServerName"] = ServerName,
            ["Messaging:TlsCaFile"] = certificates.CaPath
        };

        try
        {
            // Trip starts first: its worker declares the vhost-scoped topology
            // and its readiness flag proves all three consumers subscribed over TLS.
            await using var tripHost = new TripApiFactory().WithWebHostBuilder(builder =>
            {
                builder.UseEnvironment(Environments.Development);
                Apply(builder, brokerSettings, ("Messaging:Enabled", "true"));
                builder.ConfigureTestServices(services =>
                {
                    var existing = services.Single(x => x.ServiceType == typeof(DbContextOptions<TripDbContext>));
                    services.Remove(existing);
                    services.AddDbContext<TripDbContext>(options => options.UseNpgsql(tripSchema.ConnectionString));
                });
            });
            using var tripClient = tripHost.CreateClient();
            await WaitUntilAsync(async () =>
                (await tripClient.GetAsync("/health/ready")).IsSuccessStatusCode,
                TimeSpan.FromSeconds(60), "Trip worker did not subscribe over TLS.");

            await using var paymentHost = new WebApplicationFactory<PaymentSvc::Program>().WithWebHostBuilder(builder =>
            {
                builder.UseEnvironment(Environments.Development);
                Apply(builder, brokerSettings,
                    ("Messaging:Enabled", "true"),
                    ("ConnectionStrings:Payment", paymentSchema.ConnectionString));
            });
            using var paymentClient = paymentHost.CreateClient();
            await WaitUntilAsync(async () =>
                (await paymentClient.GetAsync("/health/ready")).IsSuccessStatusCode,
                TimeSpan.FromSeconds(30), "Payment host did not become ready.");

            await using var driverHost = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(builder =>
            {
                builder.UseEnvironment(Environments.Development);
                Apply(builder, brokerSettings,
                    ("DriverFactRelay:Enabled", "true"),
                    ("ConnectionStrings:DriverDatabase", driverSchema.ConnectionString));
            });
            using var driverClient = driverHost.CreateClient();
            await WaitUntilAsync(async () =>
                (await driverClient.GetAsync("/health/ready")).IsSuccessStatusCode,
                TimeSpan.FromSeconds(30), "Driver host did not become ready.");

            // Driver outbox relay publishes DriverAccepted over TLS to the vhost;
            // Trip/Saga/Settlement/Payment must settle the whole path.
            await WaitUntilAsync(async () =>
            {
                await using var driverDb = new DriverDb(
                    new DbContextOptionsBuilder<DriverDb>()
                        .UseNpgsql(driverSchema.ConnectionString).Options);
                var row = await driverDb.Outbox.AsNoTracking().SingleAsync();
                return row.DeliveryState == "SENT";
            }, TimeSpan.FromSeconds(60), "Driver outbox fact was not confirmed by the broker.");

            await WaitUntilAsync(async () =>
            {
                await using var paymentDb = NpgsqlDataSource.Create(paymentSchema.ConnectionString);
                await using var connection = await paymentDb.OpenConnectionAsync();
                await using var command = connection.CreateCommand();
                command.CommandText = """
                    SELECT count(*) FROM payment_operations
                    WHERE state IN ('Authorized') AND trip_id = @trip
                    """;
                command.Parameters.AddWithValue("trip", tripId);
                return (long)(await command.ExecuteScalarAsync() ?? 0L) == 1L;
            }, TimeSpan.FromSeconds(60), "Payment worker did not authorize the Trip command.");

            await WaitUntilAsync(async () =>
            {
                await using var tripDb = new TripDbContext(
                    new DbContextOptionsBuilder<TripDbContext>()
                        .UseNpgsql(tripSchema.ConnectionString).Options);
                var trip = await tripDb.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId);
                return trip.State == "READY_TO_START";
            }, TimeSpan.FromSeconds(60), "Trip did not settle after the Payment result.");

            await using (var settled = new TripDbContext(
                new DbContextOptionsBuilder<TripDbContext>()
                    .UseNpgsql(tripSchema.ConnectionString).Options))
            {
                var settledTrip = await settled.Trips.AsNoTracking().SingleAsync(x => x.TripId == tripId);
                Assert.True(settledTrip.IsPaymentAuthorized);
                Assert.Equal("READY_TO_START", settledTrip.State);
                var command = await settled.Outbox.AsNoTracking()
                    .SingleAsync(x => x.AggregateId == tripId && x.MessageType == "AuthorizePayment");
                Assert.NotNull(command.PublishedAt);
                var paymentReceipt = await settled.MessageReceipts.AsNoTracking()
                    .SingleAsync(x => x.TripId == tripId && x.MessageType == "PaymentAuthorized");
                Assert.Equal("Applied", paymentReceipt.Outcome);
            }

            // Both workers necessarily used the same vhost: queues and results
            // crossed services only inside the non-default vhost.
            await AssertTlsValidationRejectsUntrustedPeerAsync(brokerHost, brokerPort, vhost,
                brokerUser, brokerPassword, certificates);
        }
        finally
        {
            await DropSchemaAsync(tripSchema.Name);
            await DropSchemaAsync(driverSchema.Name);
            await DropSchemaAsync(paymentSchema.Name);
        }
    }

    private static async Task AssertTlsValidationRejectsUntrustedPeerAsync(string host, int port,
        string vhost, string user, string password, TestCertificates certificates)
    {
        // A CA that did not sign the broker must not be trusted.
        using var foreignCa = CreateCa("W10 Foreign CA");
        var foreignCaPath = WritePem(foreignCa.ExportCertificatePem());
        try
        {
            var wrongCa = Settings(host, port, vhost, user, password, foreignCaPath, ServerName);
            await AssertRejectedAsync(wrongCa, "a broker certificate from an untrusted CA");
        }
        finally
        {
            File.Delete(foreignCaPath);
        }

        // The server name must still be enforced; a pinned CA is not a name bypass.
        var wrongName = Settings(host, port, vhost, user, password, certificates.CaPath, "not-" + ServerName);
        await AssertRejectedAsync(wrongName, "a certificate that does not match the expected server name");
    }

    private static RabbitBrokerSettings Settings(string host, int port, string vhost, string user,
        string password, string caFile, string serverName) =>
        RabbitBrokerSettings.FromConfiguration(
            new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Messaging:Host"] = host,
                ["Messaging:Port"] = port.ToString(),
                ["Messaging:VirtualHost"] = vhost,
                ["Messaging:Username"] = user,
                ["Messaging:Password"] = password,
                ["Messaging:Tls"] = "true",
                ["Messaging:TlsServerName"] = serverName,
                ["Messaging:TlsCaFile"] = caFile
            }).Build(), isDevelopment: false);

    private static async Task AssertRejectedAsync(RabbitBrokerSettings settings, string subject)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        try
        {
            await using var connection = await settings.CreateFactory().CreateConnectionAsync(deadline.Token);
            Assert.Fail($"TLS must reject {subject}.");
        }
        catch (Exception error) when (IsTlsRejection(error))
        {
            // Rejection is the only expected outcome; a successful connection
            // (or an inconclusive timeout) would be a bypass.
        }
    }

    private static bool IsTlsRejection(Exception error)
    {
        for (Exception? current = error; current is not null; current = current.InnerException)
        {
            if (current is AuthenticationException) return true;
            if (current.Message.Contains("certificate", StringComparison.OrdinalIgnoreCase) ||
                current.Message.Contains("SSL", StringComparison.OrdinalIgnoreCase) ||
                current.Message.Contains("TLS", StringComparison.OrdinalIgnoreCase) ||
                current.Message.Contains("authentication", StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    private static IContainer BuildTlsBroker(string vhost, string user, string password,
        TestCertificates certificates)
    {
        var config = $"""
            listeners.tcp.default = 5672
            listeners.ssl.default = 5671
            ssl_options.cacertfile = /etc/rabbitmq/ca.pem
            ssl_options.certfile = /etc/rabbitmq/server.pem
            ssl_options.keyfile = /etc/rabbitmq/server.key
            ssl_options.verify = verify_none
            ssl_options.fail_if_no_peer_cert = false
            """;
        return new ContainerBuilder("rabbitmq:4.3.6-management")
            .WithEnvironment("RABBITMQ_DEFAULT_USER", user)
            .WithEnvironment("RABBITMQ_DEFAULT_PASS", password)
            .WithEnvironment("RABBITMQ_DEFAULT_VHOST", vhost)
            .WithResourceMapping(Encoding.UTF8.GetBytes(config), "/etc/rabbitmq/rabbitmq.conf",
                uid: 999, gid: 999, fileMode: UnixFileModes.UserRead | UnixFileModes.GroupRead)
            .WithResourceMapping(certificates.CaPem, "/etc/rabbitmq/ca.pem",
                uid: 999, gid: 999, fileMode: UnixFileModes.UserRead | UnixFileModes.GroupRead)
            .WithResourceMapping(certificates.ServerPem, "/etc/rabbitmq/server.pem",
                uid: 999, gid: 999, fileMode: UnixFileModes.UserRead | UnixFileModes.GroupRead)
            .WithResourceMapping(certificates.ServerKeyPem, "/etc/rabbitmq/server.key",
                uid: 999, gid: 999, fileMode: UnixFileModes.UserRead)
            .WithPortBinding(5671, true)
            .WithWaitStrategy(Wait.ForUnixContainer().UntilMessageIsLogged("Server startup complete"))
            .Build();
    }

    private static TestCertificates CreateCertificates(string serverName)
    {
        using var authority = CreateCa("W10 Test CA");
        using var serverKey = RSA.Create(2048);
        var request = new CertificateRequest($"CN={serverName}", serverKey,
            HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment, true));
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection { new("1.3.6.1.5.5.7.3.1") }, false));
        var san = new SubjectAlternativeNameBuilder();
        san.AddDnsName(serverName);
        san.AddIpAddress(IPAddress.Loopback);
        request.CertificateExtensions.Add(san.Build());
        using var issued = request.Create(authority, DateTimeOffset.UtcNow.AddMinutes(-5),
            DateTimeOffset.UtcNow.AddHours(2), RandomNumberGenerator.GetBytes(16));
        using var server = issued.CopyWithPrivateKey(serverKey);
        var caPem = authority.ExportCertificatePem();
        return new TestCertificates(WritePem(caPem), Encoding.UTF8.GetBytes(caPem),
            Encoding.UTF8.GetBytes(server.ExportCertificatePem()),
            Encoding.UTF8.GetBytes(serverKey.ExportPkcs8PrivateKeyPem()));
    }

    private static X509Certificate2 CreateCa(string name)
    {
        using var key = RSA.Create(2048);
        var request = new CertificateRequest($"CN={name}", key,
            HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(true, false, 0, true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.KeyCertSign | X509KeyUsageFlags.CrlSign, true));
        request.CertificateExtensions.Add(new X509SubjectKeyIdentifierExtension(request.PublicKey, false));
        return request.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-10),
            DateTimeOffset.UtcNow.AddHours(3));
    }

    private static string WritePem(string pem)
    {
        var path = Path.Combine(Path.GetTempPath(), "w10-broker-" + Guid.NewGuid().ToString("N") + ".pem");
        File.WriteAllText(path, pem);
        return path;
    }

    private static void Apply(IWebHostBuilder builder, Dictionary<string, string?> settings,
        params (string Key, string Value)[] extra)
    {
        foreach (var (key, value) in settings) builder.UseSetting(key, value);
        foreach (var (key, value) in extra) builder.UseSetting(key, value);
    }

    private async Task<(string DriverId, Guid Reservation, Guid TripId)> SeedReservedTripAsync(
        string connectionString)
    {
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connectionString).Options;
        await using var db = new TripDbContext(options);
        await db.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), "rider-tls-" + Guid.NewGuid().ToString("N"),
            new Trip.Domain.GeoPoint(10.77, 106.69), new Trip.Domain.GeoPoint(10.81, 106.65),
            new Trip.Domain.FareSnapshot(10000, "VND", "v1", now), now);
        await new TripRepository(db).AddAsync(trip);
        var driverId = "driver-tls-" + Guid.NewGuid().ToString("N")[..8];
        var reservation = Guid.NewGuid();
        var fact = new MessageEnvelopeV1<JsonElement>(Guid.NewGuid(), "DriverReserved", 1,
            DateTimeOffset.UtcNow, "tls-flow", "tls-cause", driverId, 1,
            JsonSerializer.SerializeToElement(new TripIntegrationFact(trip.TripId, 0, driverId, reservation), Web));
        await new TripMessageHandler(options).HandleAsync(fact, default);
        return (driverId, reservation, trip.TripId);
    }

    private static async Task SeedAcceptedDriverFactAsync(string connectionString, string driverId,
        Guid tripId, Guid reservation)
    {
        var options = new DbContextOptionsBuilder<DriverDb>()
            .UseNpgsql(connectionString).Options;
        await using var db = new DriverDb(options);
        await db.Database.MigrateAsync();
        var messageId = Guid.NewGuid();
        var operationId = Guid.NewGuid();
        var occurredAt = DateTimeOffset.UtcNow;
        var envelope = new MessageEnvelopeV1<JsonElement>(messageId, "DriverAccepted", 1, occurredAt,
            "tls-flow", "tls-cause", driverId, 2,
            JsonSerializer.SerializeToElement(new
            {
                driverId,
                tripId,
                reservationId = reservation,
                matchingRound = 0,
                releaseReason = (string?)null,
                operationId
            }, Web));
        db.Outbox.Add(new DriverOutbox
        {
            MessageId = messageId,
            DriverId = driverId,
            AggregateVersion = 2,
            MessageType = "DriverAccepted",
            SchemaVersion = 1,
            EnvelopeJson = JsonSerializer.Serialize(envelope, Web),
            OccurredAt = occurredAt.UtcDateTime,
            CorrelationId = "tls-flow",
            CausationId = "tls-cause",
            TripId = tripId,
            ReservationId = reservation,
            MatchingRound = 0
        });
        await db.SaveChangesAsync();
    }

    private async Task<Schema> CreateSchemaAsync(string prefix)
    {
        var schema = prefix + Guid.NewGuid().ToString("N");
        var builder = new NpgsqlConnectionStringBuilder(fixture.ConnectionString);
        await using (var connection = new NpgsqlConnection(builder.ConnectionString))
        {
            await connection.OpenAsync();
            await using var command = new NpgsqlCommand($"CREATE SCHEMA \"{schema}\"", connection);
            await command.ExecuteNonQueryAsync();
        }
        builder.SearchPath = schema;
        return new Schema(schema, builder.ConnectionString);
    }

    private async Task DropSchemaAsync(string schema)
    {
        await using var connection = new NpgsqlConnection(fixture.ConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand($"DROP SCHEMA IF EXISTS \"{schema}\" CASCADE", connection);
        await command.ExecuteNonQueryAsync();
    }

    private static async Task WaitUntilAsync(Func<Task<bool>> condition, TimeSpan timeout, string failure)
    {
        using var deadline = new CancellationTokenSource(timeout);
        try
        {
            while (!deadline.IsCancellationRequested)
            {
                if (await condition()) return;
                await Task.Delay(200, deadline.Token);
            }
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested)
        {
        }
        Assert.Fail(failure);
    }
}
