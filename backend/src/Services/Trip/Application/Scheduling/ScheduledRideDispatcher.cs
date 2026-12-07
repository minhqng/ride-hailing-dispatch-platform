using Microsoft.Extensions.Logging;

namespace Trip.Application.Scheduling;

// Adapter over the existing CreateRide orchestration. Scheduled rides
// intentionally pass quoteId = null so the worker prices from scratch at the
// scheduled time. The deterministic idempotency key makes a worker crash
// between Trip creation and the DISPATCHED update converge on replay.
public interface IScheduledRideTripCreator
{
    Task<CreateRideResult> CreateAsync(
        ScheduledRide ride, DateTime nowUtc, CancellationToken cancellationToken);
}

public sealed class ScheduledRideTripCreator(CreateRideHandler handler) : IScheduledRideTripCreator
{
    public Task<CreateRideResult> CreateAsync(
        ScheduledRide ride, DateTime nowUtc, CancellationToken cancellationToken) =>
        handler.HandleAsync(
            ride.RiderId,
            $"scheduled:{ride.ScheduledRideId:D}",
            ride.Pickup.Latitude,
            ride.Pickup.Longitude,
            ride.Dropoff.Latitude,
            ride.Dropoff.Longitude,
            nowUtc,
            ride.ServiceTier,
            ride.PaymentMethod,
            quoteId: null,
            cancellationToken: cancellationToken,
            promoCode: ride.PromoCode,
            stops: ride.Stops);
}

// Claim -> create -> settle. The claim transaction is closed before pricing so
// a slow route lookup never holds a Postgres row lock. Attempts are consumed by
// the claim itself; the third failed attempt is terminal.
public sealed class ScheduledRideDispatcher(
    IScheduledRideStore store,
    IScheduledRideTripCreator creator,
    ILogger<ScheduledRideDispatcher> logger)
{
    public const string ActiveTripMessage = "The Rider already has an active Trip.";
    public const string UnexpectedFailureMessage = "The scheduled ride could not be created.";

    public async Task<bool> DispatchOnceAsync(
        DateTime nowUtc, CancellationToken cancellationToken = default)
    {
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);

        await store.FailExhaustedAsync(
                now, ScheduledRidePolicy.ClaimLease, ScheduledRidePolicy.MaxAttempts,
                cancellationToken)
            .ConfigureAwait(false);

        var ride = await store.ClaimDueAsync(
                now, ScheduledRidePolicy.ClaimLease, ScheduledRidePolicy.MaxAttempts,
                cancellationToken)
            .ConfigureAwait(false);
        if (ride is null)
        {
            return false;
        }

        if (await store.HasActiveTripAsync(ride.RiderId, cancellationToken).ConfigureAwait(false))
        {
            await SettleFailureAsync(ride, ActiveTripMessage, now, cancellationToken)
                .ConfigureAwait(false);
            return true;
        }

        CreateRideResult result;
        try
        {
            result = await creator.CreateAsync(ride, now, cancellationToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            // Provider details stay out of logs and last_error.
            await SettleFailureAsync(ride, UnexpectedFailureMessage, now, cancellationToken)
                .ConfigureAwait(false);
            return true;
        }

        if (result.Trip is { } trip && result.Status is CreateRideStatus.Created or CreateRideStatus.Replay)
        {
            await store.MarkDispatchedAsync(
                    ride.ScheduledRideId, trip.TripId, now, cancellationToken)
                .ConfigureAwait(false);
            logger.LogInformation(
                "Scheduled ride {ScheduledRideId} dispatched as Trip {TripId} on attempt {Attempt}.",
                ride.ScheduledRideId, trip.TripId, ride.Attempts);
            return true;
        }

        var error = result.Status == CreateRideStatus.ActiveTripConflict
            ? ActiveTripMessage
            : result.ValidationMessage
                ?? result.ErrorCode
                ?? UnexpectedFailureMessage;

        await SettleFailureAsync(ride, error, now, cancellationToken).ConfigureAwait(false);
        return true;
    }

    private async Task SettleFailureAsync(
        ScheduledRide ride, string error, DateTime nowUtc, CancellationToken cancellationToken)
    {
        if (ride.Attempts >= ScheduledRidePolicy.MaxAttempts)
        {
            await store.MarkFailedAsync(ride.ScheduledRideId, error, nowUtc, cancellationToken)
                .ConfigureAwait(false);
            logger.LogWarning(
                "Scheduled ride {ScheduledRideId} failed permanently after {Attempts} attempts: {Reason}.",
                ride.ScheduledRideId, ride.Attempts, error);
            return;
        }

        await store.MarkRetryAsync(ride.ScheduledRideId, error, nowUtc, cancellationToken)
            .ConfigureAwait(false);
        logger.LogWarning(
            "Scheduled ride {ScheduledRideId} attempt {Attempt}/{MaxAttempts} failed: {Reason}.",
            ride.ScheduledRideId, ride.Attempts, ScheduledRidePolicy.MaxAttempts, error);
    }
}
