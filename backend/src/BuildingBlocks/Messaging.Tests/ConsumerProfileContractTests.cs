using System.Text.Json.Nodes;
using RideHailing.Messaging;

namespace Messaging.Tests;

// C-W13-01/C-W13-02: the consumer-count profiles are the experiment input.
// A profile may change only the consumer count; prefetch, retry policy and
// topology must remain byte-identical across runs. This test also binds every
// frozen value to the production constants so a code change cannot silently
// invalidate an experiment.
public sealed class ConsumerProfileContractTests
{
    private static string ProfileDirectory => Path.Combine(AppContext.BaseDirectory, "Profiles");

    private static JsonObject Load(string name)
    {
        var path = Path.Combine(ProfileDirectory, name);
        Assert.True(File.Exists(path), $"Missing experiment profile: {name}");
        return JsonNode.Parse(File.ReadAllText(path))!.AsObject();
    }

    private static JsonObject Frozen(JsonObject profile) =>
        profile["frozen"]!.AsObject().DeepClone().AsObject();

    private static JsonObject Workload(JsonObject profile) =>
        profile["workload"]!.AsObject().DeepClone().AsObject();

    [Fact]
    public void Profiles_contain_exactly_the_required_counts_and_only_count_varies()
    {
        var manifest = Load("manifest.json");
        var files = manifest["profiles"]!.AsArray().Select(x => x!.GetValue<string>()).ToArray();
        Assert.Equal(new[] { "consumers-1.json", "consumers-2.json", "consumers-4.json" }, files);

        var profiles = files.Select(Load).ToArray();
        Assert.Equal(new[] { 1, 2, 4 }, profiles.Select(x => x["consumerCount"]!.GetValue<int>()).Order().ToArray());

        var first = profiles[0];
        foreach (var profile in profiles.Skip(1))
        {
            Assert.Equal(first["target"]!.GetValue<string>(), profile["target"]!.GetValue<string>());
            Assert.Equal(Frozen(first).ToJsonString(), Frozen(profile).ToJsonString());
            Assert.Equal(Workload(first).ToJsonString(), Workload(profile).ToJsonString());
        }

        // A profile may not smuggle a changed run variable through an extra root key.
        foreach (var profile in profiles)
        {
            Assert.Equal(
                new[] { "consumerCount", "frozen", "profileId", "schemaVersion", "target", "workload" },
                profile.Select(x => x.Key).Order().ToArray());
        }
    }

    [Fact]
    public void Frozen_values_match_the_production_topology_and_retry_policy()
    {
        var manifest = Load("manifest.json");
        Assert.Equal(RabbitTopologyV1.Version, manifest["topologyVersion"]!.GetValue<string>());
        Assert.Equal(RetryPolicy.Default.Prefetch, manifest["prefetch"]!.GetValue<ushort>());
        Assert.Equal(RetryPolicy.Default.MaxAttempts, manifest["retry"]!["maxAttempts"]!.GetValue<int>());
        Assert.Equal(RetryPolicy.Default.DelayMilliseconds, manifest["retry"]!["delayMilliseconds"]!.GetValue<int>());

        var queue = RabbitTopologyV1.Queues.Single(x => x.Name == manifest["queue"]!.GetValue<string>());
        Assert.True(queue.Critical, "Payment commands are a critical quorum-backed stream.");
        Assert.Equal(manifest["exchange"]!.GetValue<string>(), queue.Exchange);
        Assert.Equal("payment.#", queue.RoutingKey);
        Assert.StartsWith("payment.", manifest["routingKey"]!.GetValue<string>());

        foreach (var file in manifest["profiles"]!.AsArray().Select(x => x!.GetValue<string>()))
        {
            var profile = Load(file);
            var frozen = Frozen(profile);
            Assert.Equal(RabbitTopologyV1.Version, frozen["topologyVersion"]!.GetValue<string>());
            Assert.Equal(RetryPolicy.Default.Prefetch, frozen["prefetch"]!.GetValue<ushort>());
            Assert.Equal(RetryPolicy.Default.MaxAttempts, frozen["retryPolicy"]!["maxAttempts"]!.GetValue<int>());
            Assert.Equal(RetryPolicy.Default.DelayMilliseconds, frozen["retryPolicy"]!["delayMilliseconds"]!.GetValue<int>());
            Assert.Equal(queue.Name, frozen["queue"]!.GetValue<string>());
            Assert.Equal(queue.Exchange, frozen["exchange"]!.GetValue<string>());
            Assert.Equal("payment", frozen["consumerService"]!.GetValue<string>());
            Assert.True(frozen["criticalQueue"]!.GetValue<bool>());
        }
    }

    [Fact]
    public void Eight_consumers_are_explicitly_excluded_as_not_useful()
    {
        var manifest = Load("manifest.json");
        var excluded = manifest["excludedConsumerCounts"]!.AsArray().Single();
        Assert.Equal(8, excluded!["count"]!.GetValue<int>());
        Assert.False(string.IsNullOrWhiteSpace(excluded["reason"]!.GetValue<string>()));
        Assert.DoesNotContain(manifest["profiles"]!.AsArray(),
            x => x!.GetValue<string>().Contains("consumers-8", StringComparison.Ordinal));
    }
}
