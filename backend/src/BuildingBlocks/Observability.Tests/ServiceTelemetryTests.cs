using OpenTelemetry.Resources;
using RideHailing.Observability;

namespace Observability.Tests;

public sealed class ServiceTelemetryTests
{
    private static IReadOnlyDictionary<string, object> Attributes(Resource resource) =>
        resource.Attributes.ToDictionary(pair => pair.Key, pair => pair.Value);

    [Theory]
    [InlineData("ride-hailing-payment", "Development", "payment-test-instance")]
    [InlineData("ride-hailing-notification", "Production", "notification-test-instance")]
    public void Resource_contains_required_attributes(string service, string environment, string instance)
    {
        var resource = ServiceTelemetry.Configure(
            ResourceBuilder.CreateEmpty(), service, environment, instance).Build();
        var attributes = Attributes(resource);

        Assert.Equal(service, attributes["service.name"]);
        Assert.Equal(instance, attributes["service.instance.id"]);
        Assert.Equal(environment, attributes["deployment.environment"]);
        Assert.Equal(ServiceTelemetry.Namespace, attributes["service.namespace"]);
    }

    [Fact]
    public void Generated_instance_identity_is_stable_for_one_service_and_unique_across_services()
    {
        var first = ServiceTelemetry.CreateInstanceId("ride-hailing-payment");
        var second = ServiceTelemetry.CreateInstanceId("ride-hailing-payment");
        var other = ServiceTelemetry.CreateInstanceId("ride-hailing-notification");

        Assert.StartsWith("ride-hailing-payment-", first, StringComparison.Ordinal);
        Assert.StartsWith("ride-hailing-notification-", other, StringComparison.Ordinal);
        Assert.NotEqual(first, second);
        Assert.NotEqual(first, other);
    }

    [Fact]
    public void Configured_process_identity_is_reused_for_the_same_service()
    {
        var first = Attributes(ServiceTelemetry.Configure(
            ResourceBuilder.CreateEmpty(), "ride-hailing-observer", "Testing").Build());
        var second = Attributes(ServiceTelemetry.Configure(
            ResourceBuilder.CreateEmpty(), "ride-hailing-observer", "Testing").Build());

        Assert.Equal(first["service.instance.id"], second["service.instance.id"]);
        Assert.NotEmpty((string)first["service.instance.id"]);
    }

    [Theory]
    [InlineData("", "Testing")]
    [InlineData(" ", "Testing")]
    [InlineData("ride-hailing-payment", "")]
    [InlineData("ride-hailing-payment", " ")]
    public void Required_identity_is_fail_closed(string service, string environment)
    {
        Assert.ThrowsAny<ArgumentException>(() =>
            ServiceTelemetry.Configure(ResourceBuilder.CreateEmpty(), service, environment));
    }
}
