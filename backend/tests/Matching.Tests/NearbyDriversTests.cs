using System.Text.Json;
using Matching.Application;

namespace Matching.Tests;

// Privacy/shape proof for the nearby read model (docs/MATCHING-REALTIME.md).
// Pure aggregation only: no Redis, no Docker, no host.
public sealed class NearbyDriversTests
{
    private static readonly DateTime T0 = new(2026, 11, 27, 10, 0, 0, DateTimeKind.Utc);

    private static NearbyDriverQuery Query(double radiusMeters = 1000, int maxResults = 8) =>
        new(10.7620, 106.6820, radiusMeters, maxResults);

    private static NearbyDriverPoint Point(string id, double latitude, double longitude) =>
        new(id, latitude, longitude, 10);

    [Theory]
    [InlineData(null, "106.6820")]
    [InlineData("10.7620", null)]
    [InlineData("", "106.6820")]
    [InlineData("not-a-number", "106.6820")]
    [InlineData("91", "106.6820")]
    [InlineData("-91", "106.6820")]
    [InlineData("10.7620", "181")]
    [InlineData("10.7620", "-181")]
    [InlineData("NaN", "106.6820")]
    [InlineData("10.7620", "Infinity")]
    public void Query_RejectsInvalidCoordinates(string? latitude, string? longitude)
    {
        Assert.False(NearbyDriversPolicy.TryCreate(latitude, longitude, null, null, out _, out var error));
        Assert.False(string.IsNullOrWhiteSpace(error));
    }

    [Theory]
    [InlineData("10.7620", "106.6820", null, 1000d)]
    [InlineData("10.7620", "106.6820", "10", 200d)]
    [InlineData("10.7620", "106.6820", "200", 200d)]
    [InlineData("10.7620", "106.6820", "5000", 5000d)]
    [InlineData("10.7620", "106.6820", "99999", 5000d)]
    public void Query_ClampsRadius(string latitude, string longitude, string? radius, double expected)
    {
        Assert.True(NearbyDriversPolicy.TryCreate(latitude, longitude, radius, null, out var query, out _));
        Assert.Equal(expected, query.RadiusMeters);
    }

    [Theory]
    [InlineData("0")]
    [InlineData("-1")]
    [InlineData("NaN")]
    [InlineData("not-a-number")]
    public void Query_RejectsNonPositiveOrInvalidRadius(string radius)
    {
        Assert.False(NearbyDriversPolicy.TryCreate("10.7620", "106.6820", radius, null, out _, out _));
    }

    [Theory]
    [InlineData(null, 8)]
    [InlineData("0", 1)]
    [InlineData("-5", 1)]
    [InlineData("999", 20)]
    public void Query_ClampsMaxResults(string? maxResults, int expected)
    {
        Assert.True(NearbyDriversPolicy.TryCreate("10.7620", "106.6820", null, maxResults, out var query, out _));
        Assert.Equal(expected, query.MaxResults);
    }

    [Fact]
    public void Projection_AggregatesIntoCoarseCells_WithoutDriverIdentity()
    {
        var drivers = Enumerable.Range(0, 4)
            .Select(i => Point($"secret-driver-{i}", 10.7620, 106.6820))
            .ToList();

        var view = NearbyDriversProjection.Project(drivers, Query(), T0);
        var cell = Assert.Single(view.Cells);

        Assert.Equal(4, cell.Count);
        Assert.Equal("3-5", view.CountBucket);
        Assert.Equal(250d, view.QuantizationMeters);
        Assert.Equal(3, view.MinimumCellCount);
        Assert.Equal("coarse-cells-v1", view.Projection);
        Assert.True(view.HintOnly);
        Assert.False(view.Truncated);

        // The centroid is quantized, never an input point.
        Assert.NotEqual(10.7620, cell.Latitude, 6);
        Assert.NotEqual(106.6820, cell.Longitude, 6);

        var json = JsonSerializer.Serialize(view, new JsonSerializerOptions(JsonSerializerDefaults.Web));
        Assert.False(json.Contains("secret-driver", StringComparison.OrdinalIgnoreCase));
        Assert.False(json.Contains("driverId", StringComparison.OrdinalIgnoreCase));
        Assert.False(json.Contains("plate", StringComparison.OrdinalIgnoreCase));

        using var document = JsonDocument.Parse(json);
        Assert.False(document.RootElement.TryGetProperty("drivers", out _));
        var properties = document.RootElement.GetProperty("cells")[0]
            .EnumerateObject().Select(p => p.Name).ToHashSet(StringComparer.OrdinalIgnoreCase);
        Assert.DoesNotContain("driverId", properties);
        Assert.DoesNotContain("plate", properties);
        Assert.Contains("latitude", properties);
        Assert.Contains("longitude", properties);
        Assert.Contains("count", properties);
    }

    [Fact]
    public void Projection_SuppressesCellsBelowKAnonymity()
    {
        var drivers = new[]
        {
            Point("driver-a", 10.7620, 106.6820),
            Point("driver-b", 10.7620, 106.6820),
        };

        var view = NearbyDriversProjection.Project(drivers, Query(), T0);

        Assert.Empty(view.Cells);
        Assert.Equal("fewer-than-3", view.CountBucket);
    }

    [Fact]
    public void Projection_EmptyProjection_IsAnEmptyCountBucket()
    {
        var view = NearbyDriversProjection.Project([], Query(), T0);

        Assert.Empty(view.Cells);
        Assert.Equal("0", view.CountBucket);
        Assert.False(view.Truncated);
    }

    [Fact]
    public void Projection_ExcludesPointsOutsideQueryRadius()
    {
        // ~11 km north of the query point, outside the 1 km radius.
        var drivers = Enumerable.Range(0, 3)
            .Select(i => Point($"far-{i}", 10.8620, 106.6820))
            .ToList();

        var view = NearbyDriversProjection.Project(drivers, Query(), T0);

        Assert.Empty(view.Cells);
        Assert.Equal("0", view.CountBucket);
    }

    [Fact]
    public void Projection_CapsCellsAndReportsTruncation()
    {
        var drivers = new List<NearbyDriverPoint>();
        for (var group = 0; group < 3; group++)
        {
            var latitude = 10.7620 + group * 0.010;
            for (var i = 0; i < 3; i++)
                drivers.Add(Point($"driver-{group}-{i}", latitude, 106.6820));
        }

        var view = NearbyDriversProjection.Project(drivers, Query(radiusMeters: 5000, maxResults: 2), T0);

        Assert.Equal(2, view.Cells.Count);
        Assert.True(view.Truncated);
        Assert.Equal("6-10", view.CountBucket);
        Assert.Equal("0-250m", view.Cells[0].DistanceBucket);
    }

    [Fact]
    public void Projection_ScanTruncationIsPropagated()
    {
        var drivers = Enumerable.Range(0, 4)
            .Select(i => Point($"driver-{i}", 10.7620, 106.6820))
            .ToList();

        var view = NearbyDriversProjection.Project(drivers, Query(), T0, scanTruncated: true);

        Assert.True(view.Truncated);
    }

    [Fact]
    public void Projection_IsDeterministic()
    {
        var drivers = Enumerable.Range(0, 4)
            .Select(i => Point($"driver-{i}", 10.7620, 106.6820))
            .ToList();
        var options = new JsonSerializerOptions(JsonSerializerDefaults.Web);

        var first = JsonSerializer.Serialize(NearbyDriversProjection.Project(drivers, Query(), T0), options);
        var second = JsonSerializer.Serialize(NearbyDriversProjection.Project(drivers, Query(), T0), options);

        Assert.Equal(first, second);
    }
}
