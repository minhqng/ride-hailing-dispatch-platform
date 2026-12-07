using Trip.Application.Scheduling;

namespace Trip.Tests.Scheduling;

// Test double for the persistence port. Mirrors the production contract:
// atomic idempotent insert, Rider-scoped cancel, lease-bounded claim, and
// bounded transition semantics. No database/container is involved.
public sealed class InMemoryScheduledRideStore : IScheduledRideStore
{
    private readonly object _gate = new();
    private readonly Dictionary<Guid, ScheduledRide> _rows = new();
    private readonly Dictionary<Guid, string> _idempotencyKeys = new();
    private readonly HashSet<string> _activeTripRiders = new(StringComparer.Ordinal);

    public void Seed(ScheduledRide ride)
    {
        lock (_gate)
        {
            _rows[ride.ScheduledRideId] = ride;
        }
    }

    public void SetActiveTrip(string riderId, bool active)
    {
        lock (_gate)
        {
            if (active)
            {
                _activeTripRiders.Add(riderId);
            }
            else
            {
                _activeTripRiders.Remove(riderId);
            }
        }
    }

    public ScheduledRide? Get(Guid id)
    {
        lock (_gate)
        {
            return _rows.TryGetValue(id, out var row) ? row : null;
        }
    }

    public IReadOnlyList<ScheduledRide> All()
    {
        lock (_gate)
        {
            return _rows.Values.ToArray();
        }
    }

    public Task<ScheduledRide?> FindByIdempotencyKeyAsync(
        string riderId, string idempotencyKey, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            foreach (var (id, key) in _idempotencyKeys)
            {
                if (string.Equals(key, idempotencyKey, StringComparison.Ordinal) &&
                    _rows.TryGetValue(id, out var row) &&
                    string.Equals(row.RiderId, riderId, StringComparison.Ordinal))
                {
                    return Task.FromResult<ScheduledRide?>(row);
                }
            }

            return Task.FromResult<ScheduledRide?>(null);
        }
    }

    public Task<ScheduledRide> AddAsync(
        ScheduledRide ride, string? idempotencyKey, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            if (idempotencyKey is not null)
            {
                foreach (var (id, key) in _idempotencyKeys)
                {
                    if (string.Equals(key, idempotencyKey, StringComparison.Ordinal) &&
                        _rows.TryGetValue(id, out var existing) &&
                        string.Equals(existing.RiderId, ride.RiderId, StringComparison.Ordinal))
                    {
                        return Task.FromResult(existing);
                    }
                }

                _idempotencyKeys[ride.ScheduledRideId] = idempotencyKey;
            }

            _rows[ride.ScheduledRideId] = ride;
            return Task.FromResult(ride);
        }
    }

    public Task<IReadOnlyList<ScheduledRide>> ListActiveAsync(
        string riderId, int limit, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            var rows = _rows.Values
                .Where(r => r.RiderId == riderId &&
                    r.Status is ScheduledRideStatus.Pending or ScheduledRideStatus.Dispatched)
                .OrderByDescending(r => r.CreatedAt)
                .ThenByDescending(r => r.ScheduledRideId)
                .Take(limit)
                .ToArray();
            return Task.FromResult<IReadOnlyList<ScheduledRide>>(rows);
        }
    }

    public Task<ScheduledRideCancelStatus> CancelAsync(
        Guid scheduledRideId, string riderId, DateTime nowUtc, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            if (!_rows.TryGetValue(scheduledRideId, out var row) ||
                !string.Equals(row.RiderId, riderId, StringComparison.Ordinal))
            {
                return Task.FromResult(ScheduledRideCancelStatus.NotFound);
            }

            if (row.Status == ScheduledRideStatus.Pending)
            {
                _rows[scheduledRideId] = row with
                {
                    Status = ScheduledRideStatus.Cancelled,
                    UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
                };
                return Task.FromResult(ScheduledRideCancelStatus.Cancelled);
            }

            return Task.FromResult(row.Status == ScheduledRideStatus.Cancelled
                ? ScheduledRideCancelStatus.Cancelled
                : ScheduledRideCancelStatus.Conflict);
        }
    }

    public Task<ScheduledRide?> ClaimDueAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
            var due = _rows.Values
                .Where(r => r.Status == ScheduledRideStatus.Pending &&
                    r.ScheduledAt <= now &&
                    r.Attempts < maxAttempts &&
                    (r.Attempts == 0 || r.UpdatedAt <= now - lease))
                .OrderBy(r => r.ScheduledAt)
                .FirstOrDefault();

            if (due is null)
            {
                return Task.FromResult<ScheduledRide?>(null);
            }

            var claimed = due with { Attempts = due.Attempts + 1, UpdatedAt = now };
            _rows[claimed.ScheduledRideId] = claimed;
            return Task.FromResult<ScheduledRide?>(claimed);
        }
    }

    public Task<bool> HasActiveTripAsync(string riderId, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            return Task.FromResult(_activeTripRiders.Contains(riderId));
        }
    }

    public Task MarkDispatchedAsync(
        Guid scheduledRideId, Guid tripId, DateTime nowUtc, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            if (_rows.TryGetValue(scheduledRideId, out var row))
            {
                _rows[scheduledRideId] = row with
                {
                    Status = ScheduledRideStatus.Dispatched,
                    TripId = tripId,
                    LastError = null,
                    UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
                };
            }

            return Task.CompletedTask;
        }
    }

    public Task MarkRetryAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            if (_rows.TryGetValue(scheduledRideId, out var row) &&
                row.Status == ScheduledRideStatus.Pending)
            {
                _rows[scheduledRideId] = row with
                {
                    Status = ScheduledRideStatus.Pending,
                    LastError = error,
                    UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
                };
            }

            return Task.CompletedTask;
        }
    }

    public Task MarkFailedAsync(
        Guid scheduledRideId, string error, DateTime nowUtc, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            if (_rows.TryGetValue(scheduledRideId, out var row) &&
                row.Status == ScheduledRideStatus.Pending)
            {
                _rows[scheduledRideId] = row with
                {
                    Status = ScheduledRideStatus.Failed,
                    LastError = error,
                    UpdatedAt = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc),
                };
            }

            return Task.CompletedTask;
        }
    }

    public Task<int> FailExhaustedAsync(
        DateTime nowUtc, TimeSpan lease, int maxAttempts, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
            var failed = 0;
            foreach (var row in _rows.Values.ToArray())
            {
                if (row.Status == ScheduledRideStatus.Pending &&
                    row.Attempts >= maxAttempts &&
                    row.UpdatedAt <= now - lease)
                {
                    _rows[row.ScheduledRideId] = row with
                    {
                        Status = ScheduledRideStatus.Failed,
                        LastError = row.LastError ?? "Retry limit reached.",
                        UpdatedAt = now,
                    };
                    failed++;
                }
            }

            return Task.FromResult(failed);
        }
    }
}
