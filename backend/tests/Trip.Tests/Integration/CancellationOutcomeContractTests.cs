using System.Data.Common;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.DependencyInjection;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class CancellationOutcomeContractTests(TripPostgresFixture postgres)
{
    private DbContextOptions<TripDbContext> Options => new DbContextOptionsBuilder<TripDbContext>()
        .UseNpgsql(postgres.ConnectionString).Options;

    private async Task<Trip.Domain.Trip> SeedAsync()
    {
        await using var db = new TripDbContext(Options);
        await db.Database.MigrateAsync();
        var now = DateTime.UtcNow;
        var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
            new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
        trip.RecordDriverReservation("cancel-outcome-driver", Guid.NewGuid(), 0, now);
        trip.RecordDriverAccepted(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, now);
        trip.MarkPaymentAuthorized(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, "auth-" + trip.TripId, now);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    private static void Authenticate(HttpClient client, string rider)
    {
        client.DefaultRequestHeaders.Add("X-Test-Sub", rider);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
    }

    [Fact]
    public async Task UnknownHttpEnvelopeRequiresExistingTripReconciliation()
    {
        var trip = await SeedAsync();
        using var factory = new TripApiFactory();
        using var configured = factory.CreateHostWithDatabase(postgres.ConnectionString);
        using var failing = configured.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
        {
            var options = services.Single(x => x.ServiceType == typeof(DbContextOptions<TripDbContext>));
            services.Remove(options);
            services.AddDbContext<TripDbContext>(x => x.UseNpgsql(postgres.ConnectionString).AddInterceptors(new CancelSaveUncertainty()));
        }));
        using var client = failing.CreateClient();
        Authenticate(client, trip.RiderId);
        using var response = await client.PostAsJsonAsync($"/rides/{trip.TripId}/cancel", new { expectedVersion = trip.Version });
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("CANCEL_UNKNOWN", body.GetProperty("code").GetString());
        Assert.Equal("RECONCILE_EXISTING", body.GetProperty("retryDirective").GetString());
        Assert.Equal(trip.TripId, body.GetProperty("resourceId").GetGuid());
    }

    [Fact]
    public async Task CommittedCancellationWithLostHttpResponseRefetchesSameTripAndStableCleanup()
    {
        var trip = await SeedAsync();
        using var factory = new TripApiFactory();
        using var host = factory.CreateHostWithDatabase(postgres.ConnectionString);
        using var lossy = host.CreateDefaultClient(new DiscardCompletedCancelResponse());
        Authenticate(lossy, trip.RiderId);
        await Assert.ThrowsAsync<HttpRequestException>(() => lossy.PostAsJsonAsync(
            $"/rides/{trip.TripId}/cancel", new { expectedVersion = trip.Version }));
        using var reader = host.CreateClient();
        Authenticate(reader, trip.RiderId);
        using var readback = await reader.GetAsync($"/rides/{trip.TripId}");
        Assert.Equal(HttpStatusCode.OK, readback.StatusCode);
        var body = await readback.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(trip.TripId, body.GetProperty("tripId").GetGuid());
        Assert.Equal("CANCELLED", body.GetProperty("state").GetString());
        using var replay = await reader.PostAsJsonAsync($"/rides/{trip.TripId}/cancel", new { expectedVersion = trip.Version });
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        await using var db = new TripDbContext(Options);
        Assert.Equal(2, await db.CleanupIntents.CountAsync(x => x.TripId == trip.TripId));
        Assert.Equal(1, await db.Trips.CountAsync(x => x.RiderId == trip.RiderId));
    }

    [Fact]
    public async Task GenuineVersionConflictRetainsConflictDirective()
    {
        var trip = await SeedAsync();
        using var factory = new TripApiFactory();
        using var client = factory.CreateClientWithDatabase(postgres.ConnectionString);
        Authenticate(client, trip.RiderId);
        using var response = await client.PostAsJsonAsync($"/rides/{trip.TripId}/cancel", new { expectedVersion = trip.Version + 1 });
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("CANCEL_CONFLICT", body.GetProperty("code").GetString());
        Assert.Equal("REFRESH_RESOURCE", body.GetProperty("retryDirective").GetString());
    }

    private sealed class CancelSaveUncertainty : SaveChangesInterceptor
    {
        public override ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData eventData,
            int result, CancellationToken cancellationToken = default) =>
            throw new IOException("Injected cancellation uncertainty after save before commit");
    }

    private sealed class DiscardCompletedCancelResponse : DelegatingHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var response = await base.SendAsync(request, ct);
            if (request.RequestUri!.AbsolutePath.EndsWith("/cancel", StringComparison.Ordinal))
            {
                response.Dispose();
                throw new HttpRequestException("Injected response loss after completed server cancellation");
            }
            return response;
        }
    }
}
