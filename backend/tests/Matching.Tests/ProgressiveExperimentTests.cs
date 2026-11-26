using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Matching.Domain;

namespace Matching.Tests;

/// <summary>
/// B-W13-M01…M05: frozen Driver datasets and a deterministic component-level
/// comparison of the nearest-only experiment policy against the production
/// progressive S0/S1/S2 policy. Both policies consume the identical dataset,
/// trip set and authority rule; eligibility/ranking are the production
/// implementations. This is a deterministic simulation, not a real HTTP or
/// device measurement; no network latency is modeled.
/// </summary>
[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class MatchingExperimentCollection
{
    public const string Name = "matching-experiment";
}

[Collection(MatchingExperimentCollection.Name)]
public sealed class ProgressiveExperimentTests
{
    private const double CenterLat = 10.762;
    private const double CenterLon = 106.682;
    private const int TripCount = 200;
    private const int Repetitions = 3;
    private static readonly int[] DatasetSizes = [50, 100, 300, 500];
    private static readonly int[] Seeds = [20261031];
    private static readonly DateTime EvaluatedAt = new(2026, 10, 31, 12, 0, 0, DateTimeKind.Utc);
    private static readonly ProgressiveMatchingPolicy Progressive = ProgressiveMatchingPolicy.Default;
    private static readonly int MaxAttemptsPerTrip =
        Progressive.S0.CandidateBudget + Progressive.S1.CandidateBudget + Progressive.S2.CandidateBudget;
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    [Theory]
    [InlineData(null, "duplicate")]
    [InlineData("", "attempts")]
    [InlineData("configured", "stale")]
    [InlineData("blocked", "accounting")]
    [InlineData(null, "ineligible")]
    public async Task Invalid_simulated_outcome_fails_before_optional_export(string? export, string defect)
    {
        var dataset = Dataset.Build(50, Seeds[0]);
        var trips = BuildTrips();
        var violations = new List<string>();
        var result = Run("nearest-only", dataset, trips, Seeds[0] + 1, violations);
        AssertUniverseShape(dataset, result, violations, 1, "nearest-only");
        Assert.Empty(violations);
        switch (defect)
        {
            case "duplicate": result = result with { MaxAssignmentsPerDriver = 2 }; break;
            case "attempts": result = result with { TotalAttempts = -1 }; break;
            case "accounting": result = result with { NoDriver = result.NoDriver + 1 }; break;
            case "stale":
                var stale = dataset.Drivers.First() with { DerivedStatus = "AVAILABLE", LocationCapturedAtUtc = EvaluatedAt.AddHours(-1) };
                ValidateAssignment(dataset with { Drivers = [stale] }, trips[0], stale.Id, 1, 1, "nearest-only", violations);
                break;
            case "ineligible":
                var offline = dataset.Drivers.First() with { DerivedStatus = "OFFLINE" };
                ValidateAssignment(dataset with { Drivers = [offline] }, trips[0], offline.Id, 1, 1, "nearest-only", violations);
                break;
        }
        AssertUniverseShape(dataset, result, violations, 1, "nearest-only");
        var exported = false;
        await Assert.ThrowsAsync<Xunit.Sdk.EmptyException>(() => AssertInvariantsAndExportAsync(violations, export,
            () => { exported = true; return Task.CompletedTask; }));
        Assert.False(exported);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("valid")]
    [InlineData("blocked")]
    public async Task Export_configuration_only_controls_artifact_IO(string? configuration)
    {
        var root = Path.Combine(Path.GetTempPath(), "progressive-export-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(root);
        try
        {
            var target = configuration is null or "" ? configuration : Path.Combine(root, configuration);
            if (configuration == "blocked") await File.WriteAllTextAsync(target!, "directory is occupied by a file");
            var called = false;
            Task Export() { called = true; Directory.CreateDirectory(target!); return File.WriteAllTextAsync(Path.Combine(target!, "proof.json"), "{}"); }
            if (configuration == "blocked")
                await Assert.ThrowsAsync<IOException>(() => AssertInvariantsAndExportAsync([], target, Export));
            else
                await AssertInvariantsAndExportAsync([], target, Export);
            Assert.Equal(!string.IsNullOrWhiteSpace(configuration), called);
            if (configuration == "valid") Assert.True(File.Exists(Path.Combine(target!, "proof.json")));
        }
        finally { Directory.Delete(root, recursive: true); }
    }

    [Fact]
    [Trait("Category", "Performance")]
    public async Task M01_M05_FrozenDatasets_NearestOnly_Versus_Progressive()
    {
        var evidenceDir = Environment.GetEnvironmentVariable("W13_EVIDENCE_DIR");
        var fixtureDir = string.IsNullOrWhiteSpace(evidenceDir) ? null
            : Path.Combine(evidenceDir, "progressive-vs-nearest", "fixtures");
        var rawDir = string.IsNullOrWhiteSpace(evidenceDir) ? null
            : Path.Combine(evidenceDir, "progressive-vs-nearest", "raw-results");
        var artifacts = new List<(string Path, string Json)>();

        var trips = BuildTrips();
        var allRows = new List<ComparisonRow>();
        var violations = new List<string>();
        var metadata = new
        {
            commit = Environment.GetEnvironmentVariable("W13_COMMIT") ?? "unknown",
            runtime = System.Runtime.InteropServices.RuntimeInformation.FrameworkDescription,
            os = System.Runtime.InteropServices.RuntimeInformation.OSDescription,
            processorCount = Environment.ProcessorCount,
            evidenceLevel = "deterministic-simulation",
            progressivePolicy = Progressive,
            baselinePolicy = "nearest-only over the S2 radius (distance ascending, no stages)",
            authorityModel = "SHA256 first byte % 100: 45/256 conflict, 30/256 rejection, 181/256 success before consumption",
            tripCount = TripCount,
            repetitions = Repetitions
        };

        foreach (var seed in Seeds)
        foreach (var size in DatasetSizes)
        {
            var dataset = Dataset.Build(size, seed);
            if (fixtureDir is not null)
                artifacts.Add((Path.Combine(fixtureDir, $"dataset-{size:D3}.json"),
                    JsonSerializer.Serialize(new
                    {
                        dataset.Seed,
                        dataset.Size,
                        dataset.Hash,
                        evaluatedAtUtc = EvaluatedAt,
                        driverCount = dataset.Drivers.Count,
                        drivers = dataset.Drivers
                    }, Json)));

            for (var repetition = 1; repetition <= Repetitions; repetition++)
            {
                var nearest = Run("nearest-only", dataset, trips, seed + repetition, violations);
                var progressive = Run("progressive-s0-s1-s2", dataset, trips, seed + repetition, violations);
                var uncapped = Run("nearest-only-uncapped", dataset, trips, seed + repetition, violations);
                AssertSameUniverse(dataset, nearest, progressive, violations, repetition);
                AssertUniverseShape(dataset, uncapped, violations, repetition, "nearest-only-uncapped");
                AssertUniverseShape(dataset, nearest, violations, repetition, "nearest-only");
                AssertUniverseShape(dataset, progressive, violations, repetition, "progressive-s0-s1-s2");
                allRows.Add(new ComparisonRow(dataset.Size, "nearest-only", repetition, nearest));
                allRows.Add(new ComparisonRow(dataset.Size, "progressive-s0-s1-s2", repetition, progressive));
                allRows.Add(new ComparisonRow(dataset.Size, "nearest-only-uncapped", repetition, uncapped));
                if (rawDir is not null)
                {
                    artifacts.Add((Path.Combine(rawDir, $"dataset-{dataset.Size:D3}-nearest-run{repetition}.json"),
                        JsonSerializer.Serialize(new { metadata, datasetSize = dataset.Size, datasetHash = dataset.Hash,
                            repetition, policy = "nearest-only", result = nearest }, Json)));
                    artifacts.Add((Path.Combine(rawDir, $"dataset-{dataset.Size:D3}-progressive-run{repetition}.json"),
                        JsonSerializer.Serialize(new { metadata, datasetSize = dataset.Size, datasetHash = dataset.Hash,
                            repetition, policy = "progressive-s0-s1-s2", result = progressive }, Json)));
                }
            }
        }

        await AssertInvariantsAndExportAsync(violations, evidenceDir, async () =>
        {
            Directory.CreateDirectory(fixtureDir!);
            Directory.CreateDirectory(rawDir!);
            foreach (var artifact in artifacts) await File.WriteAllTextAsync(artifact.Path, artifact.Json);
            var outputDir = Path.Combine(evidenceDir!, "progressive-vs-nearest");
            await File.WriteAllTextAsync(Path.Combine(outputDir, "comparison.csv"),
                "dataset_size,policy,repetition,successes,no_driver,success_rate,avg_attempts,p50_attempts,p95_attempts," +
                "avg_final_distance_m,p50_final_distance_m,p95_final_distance_m,stale_excluded," +
                "avg_policy_compute_ms,p95_policy_compute_ms,stage_s0,stage_s1,stage_s2," +
                "eligible_drivers,distinct_assigned_drivers,utilization,max_assignments_per_driver\n" +
                string.Join("\n", allRows
                    .OrderBy(r => r.DatasetSize).ThenBy(r => r.Policy).ThenBy(r => r.Period)
                    .Select(r => r.ToCsv())) + "\n");
            await File.WriteAllTextAsync(Path.Combine(outputDir, "comparison-summary.csv"),
                "dataset_size,policy,runs,success_rate_mean,success_rate_min,success_rate_max," +
                "avg_attempts_mean,avg_attempts_min,avg_attempts_max,avg_final_distance_m_mean," +
                "p95_final_distance_m_mean,avg_policy_compute_ms_mean,p95_policy_compute_ms_mean," +
                "stage_s0_mean,stage_s1_mean,stage_s2_mean,no_driver_mean,utilization_mean\n" +
                string.Join("\n", allRows
                    .GroupBy(r => (r.DatasetSize, r.Policy))
                    .OrderBy(g => g.Key.DatasetSize).ThenBy(g => g.Key.Policy)
                    .Select(ComparisonRow.ToSummaryCsv)) + "\n");
        });

    }

    private static async Task AssertInvariantsAndExportAsync(IReadOnlyCollection<string> violations,
        string? evidenceDir, Func<Task> export)
    {
        Assert.Empty(violations);
        if (!string.IsNullOrWhiteSpace(evidenceDir)) await export();
    }

    private static SimulationResult Run(string policy, Dataset dataset, IReadOnlyList<Trip> trips, int authoritySeed,
        List<string> violations)
    {
        var authority = new AuthorityModel(authoritySeed);
        var attemptsPerTrip = new List<int>();
        var computeMs = new List<double>();
        var distances = new List<double>();
        var assignedDrivers = new HashSet<string>(StringComparer.Ordinal);
        var usage = new Dictionary<string, int>(StringComparer.Ordinal);
        var stageSuccesses = new int[3];
        var noDriver = 0;
        var staleExcluded = 0;
        var successes = 0;

        foreach (var trip in trips)
        {
            string? assignedDriver = null;
            double assignedDistance = 0;
            var assignedStage = -1;
            var attempts = 0;
            if (policy.StartsWith("nearest-only", StringComparison.Ordinal))
            {
                var capped = policy == "nearest-only";
                var policyStopwatch = Stopwatch.StartNew();
                var candidates = NearestCandidates(dataset, trip, out var stale);
                policyStopwatch.Stop();
                computeMs.Add(policyStopwatch.Elapsed.TotalMilliseconds);
                staleExcluded += stale;
                foreach (var candidate in candidates)
                {
                    // The primary baseline has the same maximum number of
                    // authority attempts as the production progressive policy
                    // (5+10+20); the uncapped series is a labeled sensitivity
                    // check, not the primary comparison.
                    if (capped && attempts >= MaxAttemptsPerTrip) break;
                    attempts++;
                    if (authority.Attempt(trip.TripId, candidate.DriverId) == AuthorityOutcome.Reserved)
                    {
                        assignedDriver = candidate.DriverId;
                        assignedDistance = candidate.DistanceMeters;
                        assignedStage = 0;
                        break;
                    }
                }
            }
            else
            {
                var attempted = new HashSet<string>(StringComparer.Ordinal);
                var policyComputeMs = 0.0;
                for (var stage = 0; stage < 3 && assignedDriver is null; stage++)
                {
                    var policyStopwatch = Stopwatch.StartNew();
                    var stageCandidates = ProgressiveStageCandidates(dataset, trip, stage, attempted, out var stageStale);
                    policyStopwatch.Stop();
                    policyComputeMs += policyStopwatch.Elapsed.TotalMilliseconds;
                    staleExcluded += stageStale;
                    foreach (var candidate in stageCandidates)
                    {
                        if (!attempted.Add(candidate.DriverId)) continue;
                        attempts++;
                        if (authority.Attempt(trip.TripId, candidate.DriverId) == AuthorityOutcome.Reserved)
                        {
                            assignedDriver = candidate.DriverId;
                            assignedDistance = candidate.DistanceMeters;
                            assignedStage = stage;
                            break;
                        }
                    }
                }
                computeMs.Add(policyComputeMs);
            }

            if (attempts < 0 || (policy != "nearest-only-uncapped" && attempts > MaxAttemptsPerTrip))
                violations.Add($"{policy}: per-trip attempt budget exceeded.");
            attemptsPerTrip.Add(attempts);
            if (assignedDriver is null)
            {
                noDriver++;
                continue;
            }
            ValidateAssignment(dataset, trip, assignedDriver, assignedDistance, attempts, policy, violations);
            successes++;
            if (!assignedDrivers.Add(assignedDriver))
                violations.Add($"{policy}: driver {assignedDriver} assigned to more than one Trip.");
            usage[assignedDriver] = usage.GetValueOrDefault(assignedDriver) + 1;
            distances.Add(assignedDistance);
            stageSuccesses[assignedStage]++;
        }

        var distanceValues = distances.OrderBy(x => x).ToArray();
        var attemptValues = attemptsPerTrip.Select(x => (double)x).OrderBy(x => x).ToArray();
        var computeValues = computeMs.OrderBy(x => x).ToArray();
        var eligible = dataset.Drivers.Count(d => d.DerivedStatus == "AVAILABLE" &&
            EvaluatedAt - d.LocationCapturedAtUtc <= Progressive.S0.FreshnessThreshold);

        return new SimulationResult(
            policy,
            dataset.Size,
            dataset.Hash,
            Trips: trips.Count,
            Successes: successes,
            NoDriver: noDriver,
            SuccessRate: trips.Count == 0 ? 0 : (double)successes / trips.Count,
            TotalAttempts: attemptsPerTrip.Sum(),
            AvgAttempts: attemptsPerTrip.Count == 0 ? 0 : attemptsPerTrip.Average(),
            P50Attempts: Percentile(attemptValues, 50),
            P95Attempts: Percentile(attemptValues, 95),
            AvgFinalDistanceM: distances.Count == 0 ? 0 : distances.Average(),
            P50FinalDistanceM: Percentile(distanceValues, 50),
            P95FinalDistanceM: Percentile(distanceValues, 95),
            StaleExcluded: staleExcluded,
            AvgPolicyComputeMs: computeMs.Count == 0 ? 0 : computeMs.Average(),
            P95PolicyComputeMs: Percentile(computeValues, 95),
            StageS0: stageSuccesses[0],
            StageS1: stageSuccesses[1],
            StageS2: stageSuccesses[2],
            EligibleDrivers: eligible,
            DistinctAssignedDrivers: assignedDrivers.Count,
            Utilization: eligible == 0 ? 0 : (double)assignedDrivers.Count / eligible,
            MaxAssignmentsPerDriver: usage.Count == 0 ? 0 : usage.Values.Max(),
            InvariantViolations: violations.Count);
    }

    private static IReadOnlyList<(string DriverId, double DistanceMeters)> NearestCandidates(
        Dataset dataset, Trip trip, out int stale)
    {
        var raw = dataset.Drivers
            .Select(d => d.ToRaw(DistanceMeters(trip.Lat, trip.Lon, d.Lat, d.Lon)))
            .Where(r => r.DistanceMeters <= Progressive.S2.RadiusMeters)
            .ToList();
        var eligible = new List<DriverCandidate>();
        stale = 0;
        foreach (var candidate in raw)
        {
            switch (CandidateEligibility.Evaluate(candidate, Progressive.S2, EvaluatedAt))
            {
                case EligibilityOutcome.Eligible:
                    eligible.Add(CandidateEligibility.ToCandidate(candidate));
                    break;
                case EligibilityOutcome.StaleLocation:
                    stale++;
                    break;
            }
        }
        if (eligible.Count == 0) return [];
        return CandidateRanker.Rank(eligible, eligible.Count)
            .Select(r => (r.Candidate.DriverId, r.Candidate.DistanceMeters)).ToList();
    }

    private static IReadOnlyList<(string DriverId, double DistanceMeters)> ProgressiveStageCandidates(
        Dataset dataset, Trip trip, int stage, HashSet<string> attempted, out int stale)
    {
        var policy = Progressive.Stage(stage);
        var raw = dataset.Drivers
            .Where(d => !attempted.Contains(d.Id))
            .Select(d => d.ToRaw(DistanceMeters(trip.Lat, trip.Lon, d.Lat, d.Lon)))
            .Where(r => r.DistanceMeters <= policy.RadiusMeters)
            .ToList();
        var computation = MatchingComputation.Compute(raw, corruptExcluded: 0, policy, EvaluatedAt);
        stale = computation.Counters.StaleExcluded;
        return computation.Ranked.Select(r => (r.Candidate.DriverId, r.Candidate.DistanceMeters)).ToList();
    }

    private static void ValidateAssignment(Dataset dataset, Trip trip, string driverId,
        double distance, int attempts, string policy, List<string> violations)
    {
        var driver = dataset.Drivers.SingleOrDefault(d => d.Id == driverId);
        if (driver is null || CandidateEligibility.Evaluate(driver.ToRaw(distance), Progressive.S2, EvaluatedAt)
            is not EligibilityOutcome.Eligible)
            violations.Add($"{policy}: assigned Driver is stale, ineligible or outside the fixture.");
        if (!double.IsFinite(distance) || distance < 0 || attempts < 1 ||
            (policy != "nearest-only-uncapped" && attempts > MaxAttemptsPerTrip))
            violations.Add($"{policy}: invalid assigned distance or attempt budget.");
    }

    private static void AssertUniverseShape(Dataset dataset, SimulationResult result, List<string> violations,
        int repetition, string label)
    {
        if (result.DatasetHash != dataset.Hash || result.Trips != TripCount)
            violations.Add($"repetition {repetition}: {label} did not use the frozen dataset/trip universe.");
        if (result.MaxAssignmentsPerDriver > 1)
            violations.Add($"repetition {repetition}: {label} assigned a Driver more than once.");
        if (result.TotalAttempts < result.Successes || result.TotalAttempts < 0 ||
            Math.Abs(result.AvgAttempts * result.Trips - result.TotalAttempts) > 0.000001 ||
            (label != "nearest-only-uncapped" && result.P95Attempts > MaxAttemptsPerTrip))
            violations.Add($"repetition {repetition}: {label} attempt accounting is inconsistent.");
        if (result.Successes + result.NoDriver != TripCount)
            violations.Add($"repetition {repetition}: {label} outcome accounting is inconsistent.");
    }

    private static void AssertSameUniverse(Dataset dataset, SimulationResult nearest, SimulationResult progressive,
        List<string> violations, int repetition)
    {
        if (nearest.DatasetHash != progressive.DatasetHash || nearest.DatasetHash != dataset.Hash)
            violations.Add($"repetition {repetition}: policies did not use the identical frozen dataset.");
        if (nearest.Trips != progressive.Trips || nearest.Trips != TripCount)
            violations.Add($"repetition {repetition}: trip universe differs between policies.");
        if (nearest.MaxAssignmentsPerDriver > 1 || progressive.MaxAssignmentsPerDriver > 1)
            violations.Add($"repetition {repetition}: a Driver received more than one active assignment.");
        if (progressive.StageS0 + progressive.StageS1 + progressive.StageS2 + progressive.NoDriver != TripCount)
            violations.Add($"repetition {repetition}: progressive stage distribution does not cover every Trip.");
        if (nearest.Successes != nearest.StageS0 || nearest.NoDriver != TripCount - nearest.Successes)
            violations.Add($"repetition {repetition}: nearest-only outcome accounting is inconsistent.");
    }

    private static IReadOnlyList<Trip> BuildTrips()
    {
        var random = new Random(424242);
        return Enumerable.Range(0, TripCount).Select(index => new Trip(
            TripIdFromIndex(index),
            CenterLat + (random.NextDouble() - 0.5) * 0.008,
            CenterLon + (random.NextDouble() - 0.5) * 0.008)).ToList();
    }

    private static Guid TripIdFromIndex(int index) =>
        Guid.Parse($"00000000-0000-4000-8000-{index + 1:D12}");

    private static double DistanceMeters(double lat1, double lon1, double lat2, double lon2)
    {
        const double earthRadius = 6371000;
        var dLat = (lat2 - lat1) * Math.PI / 180;
        var dLon = (lon2 - lon1) * Math.PI / 180;
        var a = Math.Sin(dLat / 2) * Math.Sin(dLat / 2) +
            Math.Cos(lat1 * Math.PI / 180) * Math.Cos(lat2 * Math.PI / 180) *
            Math.Sin(dLon / 2) * Math.Sin(dLon / 2);
        return earthRadius * 2 * Math.Atan2(Math.Sqrt(a), Math.Sqrt(1 - a));
    }

    private static double Percentile(double[] sorted, double percentile)
    {
        if (sorted.Length == 0) return 0;
        var rank = (int)Math.Ceiling(percentile / 100d * sorted.Length) - 1;
        return sorted[Math.Clamp(rank, 0, sorted.Length - 1)];
    }

    private sealed record Trip(Guid TripId, double Lat, double Lon);

    private sealed record SimulationResult(
        string Policy, int DatasetSize, string DatasetHash, int Trips, int Successes, int NoDriver,
        double SuccessRate, int TotalAttempts, double AvgAttempts, double P50Attempts, double P95Attempts,
        double AvgFinalDistanceM, double P50FinalDistanceM, double P95FinalDistanceM, int StaleExcluded,
        double AvgPolicyComputeMs, double P95PolicyComputeMs, int StageS0, int StageS1, int StageS2,
        int EligibleDrivers, int DistinctAssignedDrivers, double Utilization, int MaxAssignmentsPerDriver,
        int InvariantViolations);

    private sealed record ComparisonRow(int DatasetSize, string Policy, int Period, SimulationResult Result)
    {
        public string ToCsv()
        {
            var r = Result;
            return string.Join(",",
                r.DatasetSize,
                r.Policy,
                Period,
                r.Successes,
                r.NoDriver,
                r.SuccessRate.ToString("F4", CultureInfo.InvariantCulture),
                r.AvgAttempts.ToString("F2", CultureInfo.InvariantCulture),
                r.P50Attempts.ToString("F1", CultureInfo.InvariantCulture),
                r.P95Attempts.ToString("F1", CultureInfo.InvariantCulture),
                r.AvgFinalDistanceM.ToString("F1", CultureInfo.InvariantCulture),
                r.P50FinalDistanceM.ToString("F1", CultureInfo.InvariantCulture),
                r.P95FinalDistanceM.ToString("F1", CultureInfo.InvariantCulture),
                r.StaleExcluded,
                r.AvgPolicyComputeMs.ToString("F3", CultureInfo.InvariantCulture),
                r.P95PolicyComputeMs.ToString("F3", CultureInfo.InvariantCulture),
                r.StageS0, r.StageS1, r.StageS2,
                r.EligibleDrivers, r.DistinctAssignedDrivers,
                r.Utilization.ToString("F4", CultureInfo.InvariantCulture),
                r.MaxAssignmentsPerDriver);
        }

        public static string ToSummaryCsv(IGrouping<(int DatasetSize, string Policy), ComparisonRow> group)
        {
            var results = group.Select(r => r.Result).ToList();
            static string Mean(List<SimulationResult> r, Func<SimulationResult, double> f) =>
                r.Average(f).ToString("F4", CultureInfo.InvariantCulture);
            static string Min(List<SimulationResult> r, Func<SimulationResult, double> f) =>
                r.Min(f).ToString("F4", CultureInfo.InvariantCulture);
            static string Max(List<SimulationResult> r, Func<SimulationResult, double> f) =>
                r.Max(f).ToString("F4", CultureInfo.InvariantCulture);
            return string.Join(",",
                group.Key.DatasetSize,
                group.Key.Policy,
                results.Count,
                Mean(results, r => r.SuccessRate), Min(results, r => r.SuccessRate), Max(results, r => r.SuccessRate),
                Mean(results, r => r.AvgAttempts), Min(results, r => r.AvgAttempts), Max(results, r => r.AvgAttempts),
                Mean(results, r => r.AvgFinalDistanceM),
                Mean(results, r => r.P95FinalDistanceM),
                Mean(results, r => r.AvgPolicyComputeMs),
                Mean(results, r => r.P95PolicyComputeMs),
                Mean(results, r => r.StageS0), Mean(results, r => r.StageS1), Mean(results, r => r.StageS2),
                Mean(results, r => r.NoDriver), Mean(results, r => r.Utilization));
        }
    }

    private sealed record Dataset(int Seed, int Size, string Hash, IReadOnlyList<SimDriver> Drivers)
    {
        public static Dataset Build(int size, int seed)
        {
            var random = new Random(seed);
            var master = new List<SimDriver>(500);
            for (var index = 0; index < 500; index++)
            {
                // Uniform over the same 6 km square for every dataset size.
                var lat = CenterLat + (random.NextDouble() - 0.5) * 0.054;
                var lon = CenterLon + (random.NextDouble() - 0.5) * 0.054;
                var statusRoll = random.NextDouble();
                var status = statusRoll < 0.85 ? "AVAILABLE" : statusRoll < 0.90 ? "OFFLINE" :
                    statusRoll < 0.95 ? "RESERVED" : "ON_TRIP";
                var stale = random.NextDouble() < 0.15;
                var capturedAt = stale ? EvaluatedAt.AddHours(-1) : EvaluatedAt.AddSeconds(-random.Next(5, 45));
                master.Add(new SimDriver($"sim-driver-{index:D4}", lat, lon, status,
                    1 + random.Next(20), capturedAt));
            }

            var selected = Enumerable.Range(0, size)
                .Select(i => master[(int)((long)i * 500 / size)])
                .OrderBy(d => d.Id, StringComparer.Ordinal)
                .ToList();
            var canonical = JsonSerializer.Serialize(new { seed, size, drivers = selected }, Json);
            var hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
            return new Dataset(seed, size, hash, selected);
        }
    }

    private sealed record SimDriver(string Id, double Lat, double Lon, string DerivedStatus,
        int ObservedDriverVersion, DateTime LocationCapturedAtUtc)
    {
        public RawCandidate ToRaw(double distanceMeters) => new(Id, distanceMeters, DerivedStatus,
            ObservedDriverVersion, LocationCapturedAtUtc, Capability: null);
    }

    private enum AuthorityOutcome { Reserved, Rejected, Conflict }

    private sealed class AuthorityModel(int seed)
    {
        private readonly HashSet<string> consumed = new(StringComparer.Ordinal);

        public AuthorityOutcome Attempt(Guid tripId, string driverId)
        {
            if (consumed.Contains(driverId)) return AuthorityOutcome.Conflict;
            var hash = SHA256.HashData(Encoding.UTF8.GetBytes($"{seed}:{tripId:N}:{driverId}"));
            var bucket = hash[0] % 100;
            if (bucket < 15)
            {
                consumed.Add(driverId);
                return AuthorityOutcome.Conflict;
            }
            if (bucket < 25) return AuthorityOutcome.Rejected;
            consumed.Add(driverId);
            return AuthorityOutcome.Reserved;
        }
    }
}
