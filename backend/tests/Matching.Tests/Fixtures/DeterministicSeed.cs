namespace Matching.Tests.Fixtures;

/// <summary>
/// Deterministic seed utility (B-W03-05). Test data only, no ranking logic.
/// Canonical: D1 near / D2 medium / D3 far + fresh/stale + status toggles.
/// PROVISIONAL: coordinates are synthetic fixtures for tests/demo only,
/// not product facts. Status strings follow 01 §3.1.
/// </summary>
public static class DeterministicSeed
{
    public sealed record SeedDriver(
        string DriverId,
        double Lat,
        double Lon,
        string Status,
        bool LocationFresh);

    public static IReadOnlyList<SeedDriver> Drivers() => new[]
    {
        new SeedDriver("D1", 10.762100, 106.682100, "AVAILABLE", true),
        new SeedDriver("D2", 10.772100, 106.692100, "AVAILABLE", true),
        new SeedDriver("D3", 10.792100, 106.712100, "AVAILABLE", false),
    };

    public static IReadOnlyList<SeedDriver> WithStatusToggles() => new[]
    {
        new SeedDriver("D1", 10.762100, 106.682100, "AVAILABLE", true),
        new SeedDriver("D2", 10.772100, 106.692100, "OFFLINE", true),
        new SeedDriver("D3", 10.792100, 106.712100, "RESERVED", false),
    };
}
