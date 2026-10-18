using Driver.Domain;

namespace Driver.Application;

/// <summary>Typed outcomes for the PostgreSQL-authoritative GoOnline command.</summary>
public abstract record GoOnlineOutcome
{
    public sealed record WentOnline(string DriverId, int Version, ReservationProjectionOutcome Projection) : GoOnlineOutcome;
    public sealed record ReplayAlreadyOnline(string DriverId, int Version) : GoOnlineOutcome;
    public sealed record NotFound() : GoOnlineOutcome;
    public sealed record StateConflict(string CurrentStatus, int CurrentVersion) : GoOnlineOutcome;
    public sealed record StaleCommand(string Reason) : GoOnlineOutcome;
    public sealed record StaleFix() : GoOnlineOutcome;
    public sealed record ValidationFailure(string Reason) : GoOnlineOutcome;
    public sealed record DependencyUnavailable(string Reason) : GoOnlineOutcome;
    public sealed record CommitOutcomeUnknown(string Reason) : GoOnlineOutcome;
}
