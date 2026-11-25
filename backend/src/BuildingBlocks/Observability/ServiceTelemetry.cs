using System.Collections.Concurrent;
using OpenTelemetry.Resources;

namespace RideHailing.Observability;

/// <summary>
/// Shared OpenTelemetry resource contract for every Ride Hailing service.
/// Service identity is per process (all SDK telemetry from the process shares
/// it); deployment environment is descriptive and never an authorization input.
/// </summary>
public static class ServiceTelemetry
{
    public const string Namespace = "ride-hailing";

    private static readonly ConcurrentDictionary<string, string> InstanceIds = new(StringComparer.Ordinal);

    public static ResourceBuilder Configure(
        ResourceBuilder builder, string serviceName, string environmentName, string? serviceInstanceId = null)
    {
        ArgumentNullException.ThrowIfNull(builder);
        if (string.IsNullOrWhiteSpace(serviceName))
            throw new ArgumentException("service.name is required.", nameof(serviceName));
        if (string.IsNullOrWhiteSpace(environmentName))
            throw new ArgumentException("deployment.environment is required.", nameof(environmentName));

        var instanceId = string.IsNullOrWhiteSpace(serviceInstanceId)
            ? InstanceIds.GetOrAdd(serviceName, CreateInstanceId)
            : serviceInstanceId.Trim();

        return builder
            .AddService(serviceName.Trim(), serviceNamespace: Namespace, serviceInstanceId: instanceId)
            .AddAttributes([new KeyValuePair<string, object>("deployment.environment", environmentName.Trim())]);
    }

    public static string CreateInstanceId(string serviceName)
    {
        if (string.IsNullOrWhiteSpace(serviceName))
            throw new ArgumentException("service.name is required.", nameof(serviceName));
        return $"{serviceName.Trim()}-{Environment.MachineName.ToLowerInvariant()}-{Guid.NewGuid():N}";
    }
}
