namespace Driver.Domain;

/// <summary>
/// Driver aggregate status. Transitions only via <see cref="DriverAggregate"/> guards;
/// version++ per transition.
/// </summary>
public enum DriverStatus
{
    Offline = 0,
    Available = 1,
    Reserved = 2,
    OnTrip = 3
}
