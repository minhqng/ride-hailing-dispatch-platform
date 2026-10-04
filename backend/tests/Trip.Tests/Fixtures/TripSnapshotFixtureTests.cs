using System.Text.Json;
using Xunit;

namespace Trip.Tests.Fixtures;

// Guards the Rider-development TripSnapshot samples: valid JSON, stable
// shape per docs/02 §10.4, and no secret/authority leakage per docs/00 §7.3.
// These fixtures are sample API data, not business authority and not the
// frozen final contract; the production mapping pipeline arrives later.
public sealed class TripSnapshotFixtureTests
{
    private static readonly (string File, string State)[] Snapshots =
    [
        ("trip-snapshot-matching.json", "MATCHING"),
        ("trip-snapshot-driver-accepted.json", "DRIVER_ACCEPTED"),
        ("trip-snapshot-recovering.json", "RECOVERING"),
        ("trip-snapshot-ready-to-start.json", "READY_TO_START"),
        ("trip-snapshot-completed.json", "COMPLETED"),
    ];

    private static readonly string[] RequiredTopLevelFields =
    [
        "tripId", "state", "statusVersion", "pickup", "dropoff",
        "fareSnapshot", "matchingSummary", "assignmentStatus",
        "pickupVerification", "paymentSummary", "createdAt", "lastUpdatedAt",
    ];

    // Must never appear as a JSON property (any depth, case-insensitive):
    // clear PINs, tokens/secrets, or local-authority booleans.
    private static readonly string[] ForbiddenProperties =
    [
        "pin", "clearPin", "pickupPin", "authToken", "token",
        "secret", "password", "paymentSuccess", "tripCompleted",
        "pickupVerified", "driverAvailable",
    ];

    public static IEnumerable<object[]> SnapshotCases() =>
        Snapshots.Select(s => new object[] { s.File, s.State });

    [Theory]
    [MemberData(nameof(SnapshotCases))]
    public void Snapshot_HasRequiredShape_AndNoForbiddenFields(string file, string expectedState)
    {
        var path = Path.Combine(
            AppContext.BaseDirectory, "Fixtures", "TripSnapshots", file);
        Assert.True(File.Exists(path), $"missing fixture: {path}");

        using var doc = JsonDocument.Parse(File.ReadAllText(path));
        var root = doc.RootElement;

        foreach (var field in RequiredTopLevelFields)
        {
            Assert.True(root.TryGetProperty(field, out _), $"missing field: {field}");
        }

        Assert.Equal(expectedState, root.GetProperty("state").GetString());

        var violations = new List<string>();
        CollectForbiddenProperties(root, "$", violations);
        Assert.Empty(violations);
    }

    private static void CollectForbiddenProperties(JsonElement element, string path, List<string> violations)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.Object:
                foreach (var property in element.EnumerateObject())
                {
                    if (ForbiddenProperties.Contains(property.Name, StringComparer.OrdinalIgnoreCase))
                    {
                        violations.Add($"{path}.{property.Name}");
                    }

                    CollectForbiddenProperties(property.Value, $"{path}.{property.Name}", violations);
                }

                break;
            case JsonValueKind.Array:
                var index = 0;
                foreach (var item in element.EnumerateArray())
                {
                    CollectForbiddenProperties(item, $"{path}[{index}]", violations);
                    index++;
                }

                break;
        }
    }
}
