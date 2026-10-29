namespace Trip.Application;

/// <summary>
/// Opt-in ordinary matching admission. When disabled, CreateRide commits only
/// its canonical state and the existing notification intent; no potentially
/// unconsumed matching command is staged.
/// </summary>
public sealed record TripMatchingAdmissionOptions
{
    public bool Enabled { get; init; }
}
