extern alias DriverSvc;

using DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Npgsql;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Trip.Domain;
using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Integration proof using real Trip cancellation, durable PostgreSQL claims,
// and Development-only Driver/Payment HTTP adapters. Tests verify owned
// database effects and replay safety. Production service identity and
// transport contracts remain external dependencies; the test-only bearer
// scheme does not supply production authorization evidence.
[Collection(TripCleanupE2ECollection.Name)]
public sealed class TripCleanupE2ETests : IAsyncLifetime
{
    private static readonly DateTime T0 = new(2026, 10, 1, 8, 0, 0, DateTimeKind.Utc);

    private static readonly string ReleaseKind = TripCleanupKinds.ReleaseReservation;
    private static readonly string VoidKind = TripCleanupKinds.VoidAuthorization;

    private readonly TripCleanupE2EFixture _e2e;

    public TripCleanupE2ETests(TripCleanupE2EFixture e2e) => _e2e = e2e;

    // Deterministic isolation: a fresh wipe before each test — otherwise the
    // Trip host's startup drain would claim leftovers from earlier tests.
    public Task InitializeAsync() => _e2e.WipeCleanupDataAsync();

    public Task DisposeAsync() => Task.CompletedTask;

    [Fact]
    public async Task Persisted_release_obligation_drains_exactly_once_through_the_real_driver()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = "cleanup-e2e-driver-release";
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 3);
        await SeedReservedTripAsync(tripId, driverId, reservationId,
            paymentAuthorized: false, paymentOperationKey: null);

        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);

        // The real Rider cancellation persists the ReleaseReservation
        // obligation and retains the assignment for exact cleanup.
        var cancel = await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), expectedVersion: 2);
        Assert.Equal(HttpStatusCode.OK, cancel);

        var beforeDrain = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Pending, beforeDrain!.ExecutorState);
        Assert.Equal(0, beforeDrain.AttemptCount);

        var summary = await PumpCleanupAsync(cleanup, driverAuthority: RealDriverAuthority());

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), summary);
        var afterDrain = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, afterDrain!.ExecutorState);
        Assert.Null(afterDrain.LastError);

        // REAL downstream business effect in the Driver-owned database.
        var driver = await DriverRowAsync(driverId);
        Assert.Equal(DriverRowStatuses.Available, driver!.Status);
        Assert.Equal(4, driver.Version);
        Assert.Null(driver.ReservationId);
        var history = await ReservationHistoryAsync(reservationId);
        Assert.NotNull(history!.ReleasedAt);

        // A second cycle must not claim the terminal row again: the release
        // effect drained exactly once against the real dependency.
        var second = await PumpCleanupAsync(cleanup, driverAuthority: RealDriverAuthority());
        Assert.Equal(0, second.Claimed);
        driver = await DriverRowAsync(driverId);
        Assert.Equal(4, driver!.Version);
        Assert.Null(driver.ReservationId);
    }

    [Fact]
    public async Task Mismatched_reservation_identity_is_rejected_without_releasing_the_driver()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = "cleanup-e2e-driver-fence";
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 3);
        await SeedReservedTripAsync(tripId, driverId, reservationId,
            paymentAuthorized: false, paymentOperationKey: null);

        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        var cancel = await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), expectedVersion: 2);
        Assert.Equal(HttpStatusCode.OK, cancel);

        // Tamper the identity: the obligation now points at a reservation
        // this driver never held, while the cancellation's legitimate release
        // obligation (drained exactly once by the first E2E test) is removed
        // so this pump isolates exactly the tampered row. The Driver fence
        // must reject it loudly.
        var wrongReservation = Guid.NewGuid();
        await InsertReleaseIntentAsync(cleanup, tripId, wrongReservation, driverId);
        await DeleteIntentAsync(cleanup, tripId, reservationId);

        var summary = await PumpCleanupAsync(cleanup, driverAuthority: RealDriverAuthority());

        Assert.Equal(new TripCleanupDrainSummary(1, 0, 1, 0), summary);
        var row = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, wrongReservation);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row!.ExecutorState);
        Assert.Contains("StaleReservationConflict", row.LastError);
        // No release effect: the driver stays RESERVED under the real fence.
        var driver = await DriverRowAsync(driverId);
        Assert.Equal(DriverRowStatuses.Reserved, driver!.Status);
        Assert.Equal(3, driver.Version);
        Assert.Equal(reservationId, driver.ReservationId);
    }

    [Fact]
    public async Task Missing_cleanup_credential_fails_closed_and_keeps_the_driver()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = "cleanup-e2e-driver-unauth";
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 3);
        await SeedReservedTripAsync(tripId, driverId, reservationId,
            paymentAuthorized: false, paymentOperationKey: null);

        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        var cancel = await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), expectedVersion: 2);
        Assert.Equal(HttpStatusCode.OK, cancel);

        // Production transport without a configured credential: no
        // Authorization header is sent and the Driver side fails closed.
        var summary = await PumpCleanupAsync(cleanup, driverAuthority: RealDriverAuthority(bearer: false));

        Assert.Equal(new TripCleanupDrainSummary(1, 0, 0, 1), summary);
        var row = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Pending, row!.ExecutorState);
        Assert.Equal(1, row.AttemptCount);
        Assert.Contains("retrying same identity", row.LastError);
        var driver = await DriverRowAsync(driverId);
        Assert.Equal(DriverRowStatuses.Reserved, driver!.Status);
        Assert.Equal(3, driver.Version);

        // With the credential configured, the same exact obligation drains.
        var authorizedSummary = await PumpCleanupAsync(
            cleanup, driverAuthority: RealDriverAuthority(bearer: true));
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), authorizedSummary);
        var drained = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, drained!.ExecutorState);
        Assert.Equal(4, (await DriverRowAsync(driverId))!.Version);
    }

    [Fact]
    public async Task Persisted_obligations_drain_exactly_once_through_the_real_driver_and_payment()
    {
        var tripId = Guid.NewGuid();
        const string authKey = "cleanup-e2e-void-auth";
        const string driverId = "cleanup-e2e-driver-full";
        var reservationId = Guid.NewGuid();
        await SeedPaymentAuthorizationAsync(authKey, tripId, amountMinor: 185000, currency: "VND");
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 2);
        await SeedReservedTripAsync(tripId, driverId, reservationId,
            paymentAuthorized: true, paymentOperationKey: authKey);

        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        var cancel = await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), expectedVersion: 4);
        Assert.Equal(HttpStatusCode.OK, cancel);

        // The real cancellation persisted BOTH obligations; one pump drains
        // them through the real Driver release fence AND the real Payment
        // simulator and settles both obligations terminally.
        var summary = await PumpCleanupAsync(
            cleanup, driverAuthority: RealDriverAuthority(), paymentAuthority: RealPaymentAuthority());
        Assert.Equal(new TripCleanupDrainSummary(2, 2, 0, 0), summary);

        // REAL Payment effect: the derived void key settled VOIDED durably.
        var voidReconcile = await _e2e.PaymentHost.CreateClient().GetAsync(
            $"/dev/payment/operations/{Uri.EscapeDataString(VoidKeyFor(authKey))}/reconcile");
        Assert.Equal(HttpStatusCode.OK, voidReconcile.StatusCode);
        var payload = await voidReconcile.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("VOIDED", payload.GetProperty("outcome").GetString());

        // REAL Driver effect for the paired release obligation.
        var driver = await DriverRowAsync(driverId);
        Assert.Equal(DriverRowStatuses.Available, driver!.Status);
        Assert.Equal(3, driver.Version);
        Assert.Null(driver.ReservationId);

        Assert.Equal((int)TripCleanupExecutionState.Completed,
            (await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId))!.ExecutorState);
        Assert.Equal((int)TripCleanupExecutionState.Completed,
            (await LoadIntentRowAsync(cleanup, tripId, VoidKind, authKey))!.ExecutorState);

        // A second cycle must not claim the terminal rows again: both real
        // effects happened exactly once against their owning services.
        var second = await PumpCleanupAsync(
            cleanup, driverAuthority: RealDriverAuthority(), paymentAuthority: RealPaymentAuthority());
        Assert.Equal(0, second.Claimed);
        Assert.Equal(2, await CountPaymentOperationsAsync(authKey, VoidKeyFor(authKey)));
        Assert.Equal(3, (await DriverRowAsync(driverId))!.Version);
    }

    [Fact]
    public async Task Payment_binding_rejects_void_without_durable_authorization_evidence()
    {
        var tripId = Guid.NewGuid();
        const string ghostKey = "cleanup-e2e-void-ghost";
        const string driverId = "cleanup-e2e-driver-ghost";
        var reservationId = Guid.NewGuid();
        // No authorization for the void operation key exists on the Payment
        // ledger: the obligation identity is unverifiable, never a success.
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 2);
        await SeedReservedTripAsync(tripId, driverId, reservationId,
            paymentAuthorized: true, paymentOperationKey: ghostKey);

        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        var cancel = await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), expectedVersion: 4);
        Assert.Equal(HttpStatusCode.OK, cancel);

        var summary = await PumpCleanupAsync(cleanup, paymentAuthority: RealPaymentAuthority());

        Assert.Equal(new TripCleanupDrainSummary(1, 0, 1, 0), summary);
        var row = await LoadIntentRowAsync(cleanup, tripId, VoidKind, ghostKey);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row!.ExecutorState);
        Assert.Contains("PAYMENT_NOT_AUTHORIZED", row.LastError);
        // No payment operation minted, no driver release performed.
        Assert.Equal(0, await CountPaymentOperationsAsync(ghostKey, VoidKeyFor(ghostKey)));
        Assert.Equal(DriverRowStatuses.Reserved, (await DriverRowAsync(driverId))!.Status);
        // The paired ReleaseReservation obligation stays pending (this pump
        // has no driver transport): visible pending work, never silently
        // skipped, never fabricated into completion.
        Assert.Equal((int)TripCleanupExecutionState.Pending,
            (await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId))!.ExecutorState);
    }

    [Fact]
    public async Task Conflicting_payment_operation_never_completes_another_trips_cleanup()
    {
        var tripId = Guid.NewGuid();
        var otherTripId = Guid.NewGuid();
        var authKey = $"cleanup-collision-{tripId:N}";
        var otherAuthKey = $"cleanup-other-{otherTripId:N}";
        var voidKey = VoidKeyFor(authKey);
        await SeedPaymentAuthorizationAsync(otherAuthKey, otherTripId, 185000, "VND");
        using var payment = _e2e.PaymentHost.CreateClient();
        using (var otherVoid = await payment.PostAsJsonAsync($"/dev/payment/operations/{voidKey}", new
        {
            tripId = otherTripId, operationType = "Void", amountMinor = 185000,
            currency = "VND", mode = "Success", authorizationOperationKey = otherAuthKey,
        }))
            Assert.Equal(HttpStatusCode.OK, otherVoid.StatusCode);
        var otherOperationBefore = await PaymentOperationJsonAsync(voidKey);

        await SeedPaymentAuthorizationAsync(authKey, tripId, 185000, "VND");
        await SeedReservedTripAsync(tripId, "cleanup-collision-driver", Guid.NewGuid(), true, authKey);
        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        Assert.Equal(HttpStatusCode.OK, await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), 4));

        using (var refusal = await payment.PostAsJsonAsync($"/dev/payment/operations/{voidKey}", new
        {
            tripId, operationType = "Void", amountMinor = 185000,
            currency = "VND", mode = "Success", authorizationOperationKey = authKey,
        }))
        {
            Assert.Equal(HttpStatusCode.Conflict, refusal.StatusCode);
            var body = await refusal.Content.ReadFromJsonAsync<JsonElement>();
            Assert.Equal("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST", body.GetProperty("errorCode").GetString());
        }

        var authority = RealPaymentAuthority();
        var verdict = await authority.VoidAsync(new(authKey, tripId, 185000, "VND"), CancellationToken.None);
        Assert.IsType<PaymentVoidVerdict.PermanentFailure>(verdict);
        Assert.Equal(new TripCleanupDrainSummary(1, 0, 1, 0),
            await PumpCleanupAsync(cleanup, paymentAuthority: authority));
        var obligation = await LoadIntentRowAsync(cleanup, tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, obligation!.ExecutorState);
        Assert.Null(obligation.CompletedUtc);
        Assert.Contains("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST", obligation.LastError);

        using var reconcile = await payment.GetAsync($"/dev/payment/operations/{authKey}/reconcile");
        reconcile.EnsureSuccessStatusCode();
        Assert.Equal("AUTHORIZED", (await reconcile.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("outcome").GetString());
        Assert.Equal(0, await CountConfirmedVoidEffectsAsync(tripId));
        Assert.Equal(otherOperationBefore, await PaymentOperationJsonAsync(voidKey));
        Assert.Equal(0, (await PumpCleanupAsync(cleanup, paymentAuthority: authority)).Claimed);
    }

    [Fact]
    public async Task Lost_payment_response_replays_the_same_void_and_confirms_only_its_effect()
    {
        var tripId = Guid.NewGuid();
        var authKey = $"cleanup-payment-lost-{tripId:N}";
        await SeedPaymentAuthorizationAsync(authKey, tripId, 185000, "VND");
        await SeedReservedTripAsync(tripId, "cleanup-payment-lost-driver", Guid.NewGuid(), true, authKey);
        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        Assert.Equal(HttpStatusCode.OK, await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), 4));
        using var loss = new LoseFirstPaymentResponse(_e2e.PaymentHost.Server.CreateHandler());
        using var client = new HttpClient(loss) { BaseAddress = new Uri("http://payment-e2e.test/") };
        var authority = new HttpPaymentVoidAuthority(client);

        Assert.Equal(0, (await PumpCleanupAsync(cleanup, paymentAuthority: authority)).Completed);
        Assert.Equal(1, await CountConfirmedVoidEffectsAsync(tripId));
        var committedVoid = await PaymentOperationJsonAsync(VoidKeyFor(authKey));
        var pending = await LoadIntentRowAsync(cleanup, tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.Executing, pending!.ExecutorState);
        Assert.Null(pending.CompletedUtc);
        await using (var expire = cleanup.TripDataSource.CreateCommand(
            "UPDATE trip_cleanup_intents SET \"ClaimExpiresUtc\" = now() - interval '1 second' WHERE \"TripId\" = @trip"))
        {
            expire.Parameters.AddWithValue("trip", tripId);
            await expire.ExecuteNonQueryAsync();
        }

        Assert.Equal(1, (await PumpCleanupAsync(cleanup, paymentAuthority: authority)).Completed);
        var settled = await LoadIntentRowAsync(cleanup, tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.Completed, settled!.ExecutorState);
        Assert.Equal(2, settled.AttemptCount);
        Assert.NotNull(settled.CompletedUtc);
        Assert.IsType<PaymentVoidVerdict.Voided>(await authority.VoidAsync(
            new(authKey, tripId, 185000, "VND"), CancellationToken.None));
        Assert.Equal(1, await CountConfirmedVoidEffectsAsync(tripId));
        Assert.Equal(committedVoid, await PaymentOperationJsonAsync(VoidKeyFor(authKey)));
        Assert.Equal(3, loss.PostPaths.Count);
        Assert.All(loss.PostPaths, path => Assert.Equal($"/dev/payment/operations/{VoidKeyFor(authKey)}", path));
    }

    private sealed class LoseFirstPaymentResponse(HttpMessageHandler inner) : DelegatingHandler(inner)
    {
        public List<string> PostPaths { get; } = [];
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var response = await base.SendAsync(request, cancellationToken);
            if (request.Method == HttpMethod.Post)
            {
                PostPaths.Add(request.RequestUri!.AbsolutePath);
                if (PostPaths.Count == 1)
                {
                    response.EnsureSuccessStatusCode();
                    response.Dispose();
                    throw new HttpRequestException("Response lost after the real Payment host committed the void.");
                }
            }
            return response;
        }
    }

    private async Task<string> PaymentOperationJsonAsync(string key)
    {
        await using var source = NpgsqlDataSource.Create(_e2e.PaymentConnectionString);
        await using var command = source.CreateCommand("SELECT row_to_json(p)::text FROM payment_operations p WHERE operation_key=@key");
        command.Parameters.AddWithValue("key", key);
        return (string)(await command.ExecuteScalarAsync())!;
    }

    private async Task<long> CountConfirmedVoidEffectsAsync(Guid tripId)
    {
        await using var source = NpgsqlDataSource.Create(_e2e.PaymentConnectionString);
        await using var command = source.CreateCommand(
            "SELECT count(*) FROM payment_operations WHERE trip_id=@trip AND operation_type='Void' AND state='Voided'");
        command.Parameters.AddWithValue("trip", tripId);
        return (long)(await command.ExecuteScalarAsync())!;
    }

    [Fact]
    public async Task Development_cleanup_wiring_registers_hosted_executor_and_transports()
    {
        await using var cleanup = await StartCleanupConfiguredTripHostAsync(Guid.NewGuid(), enableScheduler: true);
        var hosted = cleanup.Host.Services.GetServices<IHostedService>()
            .OfType<TripCleanupExecutor>().ToArray();
        Assert.Single(hosted);

        // The real Development HTTP authority adapters are registered for the
        // configured transports.
        Assert.IsType<HttpDriverReleaseAuthority>(
            cleanup.Host.Services.GetService<IDriverReleaseAuthority>());
        Assert.IsType<HttpPaymentVoidAuthority>(
            cleanup.Host.Services.GetService<IPaymentVoidAuthority>());
    }

    [Fact]
    public async Task Production_driver_does_not_expose_unapproved_cleanup_transport()
    {
        using var production = _e2e.DriverHost.WithWebHostBuilder(builder => builder.UseEnvironment("Production"));
        using var client = production.CreateClient();
        client.DefaultRequestHeaders.Authorization = new("Bearer", BearerCleanupExecutorOptions.TestCleanupBearerToken);
        using var response = await client.PostAsJsonAsync("/internal/driver/release", new
        {
            tripId = Guid.NewGuid(), driverId = "production-boundary", reservationId = Guid.NewGuid()
        });
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }

    // ---------- deterministic pump with the real Development transports ----------

    [Fact]
    public async Task Lost_response_after_real_driver_commit_replays_without_second_release_effect()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = "cleanup-e2e-lost-response";
        await SeedReservedDriverAsync(driverId, reservationId, tripId, version: 3);
        await SeedReservedTripAsync(tripId, driverId, reservationId, false, null);
        await using var cleanup = await StartCleanupConfiguredTripHostAsync(tripId);
        Assert.Equal(HttpStatusCode.OK, await CancelRideAsync(cleanup.Client, tripId, previewRider(tripId), 2));

        var lost = new LoseFirstReleaseResponse(RealDriverAuthority());
        Assert.Equal(0, (await PumpCleanupAsync(cleanup, driverAuthority: lost)).Completed);
        var committed = await DriverRowAsync(driverId);
        Assert.Equal(DriverRowStatuses.Available, committed!.Status);
        Assert.Equal(4, committed.Version);
        Assert.NotNull((await ReservationHistoryAsync(reservationId))!.ReleasedAt);
        var leased = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Executing, leased!.ExecutorState);
        Assert.Null(leased.CompletedUtc);
        await using var connection = await cleanup.TripDataSource.OpenConnectionAsync();
        await using var expire = connection.CreateCommand();
        expire.CommandText = "UPDATE trip_cleanup_intents SET \"ClaimExpiresUtc\" = now() - interval '1 second' WHERE \"TripId\" = @trip";
        expire.Parameters.AddWithValue("trip", tripId);
        await expire.ExecuteNonQueryAsync();

        Assert.Equal(1, (await PumpCleanupAsync(cleanup, driverAuthority: lost)).Completed);
        Assert.IsType<DriverReleaseVerdict.ReplayAlreadyReleased>(lost.LastVerdict);
        Assert.Equal(4, (await DriverRowAsync(driverId))!.Version);
        var settled = await LoadIntentRowAsync(cleanup, tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, settled!.ExecutorState);
        Assert.Equal(2, settled.AttemptCount);
        Assert.NotNull(settled.CompletedUtc);
    }

    private sealed class LoseFirstReleaseResponse(IDriverReleaseAuthority inner) : IDriverReleaseAuthority
    {
        private bool _lose = true;
        public DriverReleaseVerdict? LastVerdict { get; private set; }
        public async Task<DriverReleaseVerdict> ReleaseAsync(DriverReleaseInvocation invocation, CancellationToken cancellationToken)
        {
            LastVerdict = await inner.ReleaseAsync(invocation, cancellationToken);
            if (_lose)
            {
                _lose = false;
                Assert.IsType<DriverReleaseVerdict.Released>(LastVerdict);
                throw new HttpRequestException("Response lost after the real Driver committed release.");
            }
            return LastVerdict;
        }
    }

    private static string VoidKeyFor(string authorizationOperationKey) =>
        HttpPaymentVoidAuthority.DeriveVoidOperationKey(authorizationOperationKey);

    private HttpDriverReleaseAuthority RealDriverAuthority(bool bearer = true)
    {
        var client = new HttpClient(_e2e.DriverHost.Server.CreateHandler())
        {
            BaseAddress = new Uri("http://driver-e2e.test/"),
        };
        if (bearer)
        {
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue(
                "Bearer", BearerCleanupExecutorOptions.TestCleanupBearerToken);
        }
        return new(client);
    }

    private HttpPaymentVoidAuthority RealPaymentAuthority() =>
        new(new HttpClient(_e2e.PaymentHost.Server.CreateHandler())
        {
            BaseAddress = new Uri("http://payment-e2e.test/"),
        });

    private static async Task<TripCleanupDrainSummary> PumpCleanupAsync(
        HostedCleanup cleanup,
        IDriverReleaseAuthority? driverAuthority = null,
        IPaymentVoidAuthority? paymentAuthority = null)
    {
        var services = new ServiceCollection();
        if (driverAuthority is not null) services.AddSingleton(driverAuthority);
        if (paymentAuthority is not null) services.AddSingleton(paymentAuthority);
        var executor = new TripCleanupExecutor(
            cleanup.TripDataSource,
            services.BuildServiceProvider(),
            Options.Create(new TripCleanupExecutorOptions
            {
                RetryDelaySeconds = 0,
                PollIntervalSeconds = 3600,
                LeaseSeconds = 300,
                MaxAttempts = 6,
            }),
            NullLogger<TripCleanupExecutor>.Instance);
        return await executor.RunOnceAsync(CancellationToken.None);
    }

    // ---------- Trip host plumbing (real production entrypoint) ----------

    private static string previewRider(Guid tripId) => "cleanup-e2e-rider-" + tripId.ToString("N")[..8];

    private async Task<HttpStatusCode> CancelRideAsync(
        HttpClient client, Guid tripId, string riderId, long expectedVersion)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, $"/rides/{tripId}/cancel")
        {
            Content = JsonContent.Create(new { expectedVersion }),
        };
        request.Headers.Add("X-Test-Sub", riderId);
        request.Headers.Add("X-Test-Role", "Rider");
        using var response = await client.SendAsync(request);
        return response.StatusCode;
    }

    // Per-test disposable Trip production entrypoint with the cleanup
    // section enabled. Host settings travel via UseSetting: Program's
    // startup-time branching (Cleanup:Enabled, the owned connection string)
    // evaluates the HostConfiguration, not later web-level config sources.
    // Disable the scheduled instance and explicitly pump the real executor:
    // BackgroundService's asynchronous startup otherwise races cancellation.
    private async Task<HostedCleanup> StartCleanupConfiguredTripHostAsync(Guid tripId, bool enableScheduler = false)
    {
        var baseFactory = new TripApiFactory();
        var host = baseFactory.CreateHostWithDatabase(_e2e.TripConnectionString);
        host = host.WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("ConnectionStrings:TripDatabase", _e2e.TripConnectionString);
            builder.UseSetting("Cleanup:Enabled", "true");
            builder.UseSetting("Cleanup:PollIntervalSeconds", "3600");
            builder.UseSetting("Cleanup:LeaseSeconds", "300");
            builder.UseSetting("Cleanup:DriverBaseUrl", "http://cleanup-e2e-driver-wiring.test/");
            builder.UseSetting("Cleanup:DriverBearerToken", BearerCleanupExecutorOptions.TestCleanupBearerToken);
            builder.UseSetting("Cleanup:PaymentBaseUrl", "http://cleanup-e2e-payment-wiring.test/");
            builder.ConfigureTestServices(services =>
            {
                var scheduler = services.Single(d => d.ServiceType == typeof(IHostedService)
                    && d.ImplementationType == typeof(TripCleanupExecutor));
                if (!enableScheduler) services.Remove(scheduler);
            });
        });

        // Guard against silently testing against an unconfigured Trip host:
        // the cleanup-enabled Program requires the owned connection string.
        using (var scope = host.Services.CreateScope())
        {
            var context = scope.ServiceProvider.GetRequiredService<TripDbContext>();
            Assert.True(context.Database.CanConnect(),
                "The cleanup-configured Trip host must bind the TripDbContext.");
        }

        var client = host.CreateClient();
        // Per-test rider identity defaults; cancellation requests carry their
        // own explicit identity headers.
        client.DefaultRequestHeaders.Add("X-Test-Sub", previewRider(tripId));
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        return new HostedCleanup(host, client, NpgsqlDataSource.Create(_e2e.TripConnectionString));
    }

    private sealed class HostedCleanup : IAsyncDisposable
    {
        public HostedCleanup(
            WebApplicationFactory<Program> host,
            HttpClient client,
            NpgsqlDataSource tripDataSource)
        {
            Host = host;
            Client = client;
            TripDataSource = tripDataSource;
        }

        public WebApplicationFactory<Program> Host { get; }

        public HttpClient Client { get; }

        public NpgsqlDataSource TripDataSource { get; }

        public async ValueTask DisposeAsync()
        {
            TripDataSource.Dispose();
            await Host.DisposeAsync();
        }
    }

    // ---------- seeding through each service's OWN types (test setup only) ----------

    private static DbContextOptions<TripDbContext> TripOptions(TripCleanupE2EFixture e2e) =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(e2e.TripConnectionString).Options;

    /// <summary>Seeds a reserved driver row through the Driver-owned types.</summary>
    private async Task SeedReservedDriverAsync(
        string driverId, Guid reservationId, Guid tripId, int version)
    {
        var now = DateTime.UtcNow;
        await using var db = new DriverDbContext(_e2e.DriverDbContextOptions());
        db.Drivers.Add(DriverRecord.Create(
            driverId, DriverRowStatuses.Reserved, version, reservationId, tripId, now));
        db.ReservationHistory.Add(DriverReservationHistoryRecord.AtReserve(
            reservationId, driverId, tripId, now, version));
        await db.SaveChangesAsync();
    }

    /// <summary>
    /// Seeds a reserved trip through the REAL domain aggregate and repository
    /// (public production path), including full authority columns for the
    /// cancellation mapper.
    /// </summary>
    private async Task SeedReservedTripAsync(
        Guid tripId, string driverId, Guid reservationId,
        bool paymentAuthorized, string? paymentOperationKey)
    {
        var trip = Trip.Domain.Trip.Create(
            tripId, previewRider(tripId),
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "cleanup-e2e-v1", T0), T0);
        Assert.True(trip.RecordDriverReservation(driverId, reservationId, 0, T0.AddMinutes(1)));
        if (paymentAuthorized)
        {
            Assert.True(trip.RecordDriverAccepted(driverId, reservationId, 0, T0.AddMinutes(2)));
            Assert.True(trip.MarkPaymentAuthorized(
                driverId, reservationId, 0,
                paymentOperationKey ?? throw new InvalidOperationException("void seed needs op key"),
                T0.AddMinutes(3)));
        }

        await using var db = new TripDbContext(TripOptions(_e2e));
        await new TripRepository(db).AddAsync(trip);
    }

    /// <summary>Payments the seeded authorization against the REAL Payment host.</summary>
    private async Task SeedPaymentAuthorizationAsync(
        string operationKey, Guid tripId, long amountMinor, string currency)
    {
        using var response = await _e2e.PaymentHost.CreateClient().PostAsJsonAsync(
            $"/dev/payment/operations/{Uri.EscapeDataString(operationKey)}",
            new
            {
                tripId,
                operationType = "authorize",
                amountMinor,
                currency,
                mode = "Success",
            });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private async Task InsertReleaseIntentAsync(
        HostedCleanup cleanup, Guid tripId, Guid reservationId, string driverId)
    {
        await using var connection = await cleanup.TripDataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO trip_cleanup_intents
                ("TripId", "Kind", "Identity", "DriverId", "MatchingRound", "CreatedAt")
            VALUES (@tripId, @kind, @identity, @driverId, 0, now())
            """;
        command.Parameters.AddWithValue("tripId", tripId);
        command.Parameters.AddWithValue("kind", ReleaseKind);
        command.Parameters.AddWithValue("identity", reservationId.ToString("D"));
        command.Parameters.AddWithValue("driverId", driverId);
        await command.ExecuteNonQueryAsync();
    }

    private async Task DeleteIntentAsync(HostedCleanup cleanup, Guid tripId, Guid reservationId)
    {
        await using var connection = await cleanup.TripDataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = """
            DELETE FROM trip_cleanup_intents
            WHERE "TripId" = @tripId AND "Identity" = @identity
            """;
        command.Parameters.AddWithValue("tripId", tripId);
        command.Parameters.AddWithValue("identity", reservationId.ToString("D"));
        await command.ExecuteNonQueryAsync();
    }

    private async Task<TripCleanupRow?> LoadIntentRowAsync(
        HostedCleanup cleanup, Guid tripId, string kind, string identity)
    {
        await using var connection = await cleanup.TripDataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT "ExecutorState", "AttemptCount", "LastError",
                   "ClaimedBy", "ClaimExpiresUtc", "CompletedUtc"
            FROM trip_cleanup_intents
            WHERE "TripId" = @tripId AND "Kind" = @kind AND "Identity" = @identity
            """;
        command.Parameters.AddWithValue("tripId", tripId);
        command.Parameters.AddWithValue("kind", kind);
        command.Parameters.AddWithValue("identity", identity);
        await using var reader = await command.ExecuteReaderAsync();
        if (!await reader.ReadAsync()) return null;
        return new TripCleanupRow(
            reader.GetInt32(0),
            reader.GetInt32(1),
            reader.IsDBNull(2) ? null : reader.GetString(2),
            reader.IsDBNull(3) ? null : reader.GetString(3),
            reader.IsDBNull(4) ? null : reader.GetDateTime(4),
            reader.IsDBNull(5) ? null : reader.GetDateTime(5));
    }

    private Task<TripCleanupRow?> LoadIntentRowAsync(
        HostedCleanup cleanup, Guid tripId, string kind, Guid reservationId) =>
        LoadIntentRowAsync(cleanup, tripId, kind, reservationId.ToString("D"));

    private async Task<DriverRecord?> DriverRowAsync(string driverId)
    {
        await using var db = new DriverDbContext(_e2e.DriverDbContextOptions());
        return await db.Drivers.AsNoTracking()
            .SingleOrDefaultAsync(d => d.DriverId == driverId);
    }

    private async Task<DriverReservationHistoryRecord?> ReservationHistoryAsync(Guid reservationId)
    {
        await using var db = new DriverDbContext(_e2e.DriverDbContextOptions());
        return await db.ReservationHistory.AsNoTracking()
            .SingleOrDefaultAsync(h => h.ReservationId == reservationId);
    }

    private async Task<long> CountPaymentOperationsAsync(params string[] operationKeys)
    {
        await using var connection = new NpgsqlConnection(_e2e.PaymentConnectionString);
        await connection.OpenAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT COUNT(*) FROM payment_operations
            WHERE operation_key = ANY(@keys)
            """;
        command.Parameters.Add(new NpgsqlParameter
        {
            ParameterName = "keys",
            NpgsqlDbType = NpgsqlTypes.NpgsqlDbType.Array | NpgsqlTypes.NpgsqlDbType.Text,
            Value = operationKeys,
        });
        return (long)(await command.ExecuteScalarAsync())!;
    }
}
