using Microsoft.Extensions.Configuration;
using RideHailing.Messaging;

namespace Messaging.Tests;

public sealed class RabbitBrokerSettingsTests
{
    private static IConfiguration Configuration(params (string Key, string? Value)[] values) =>
        new ConfigurationBuilder()
            .AddInMemoryCollection(values.ToDictionary(x => x.Key, x => x.Value))
            .Build();

    private static IConfiguration WithCredentials(params (string Key, string? Value)[] values) =>
        Configuration(
        [
            ("Messaging:Username", "ride"),
            ("Messaging:Password", "not-a-real-secret"),
            .. values
        ]);

    [Fact]
    public void Development_defaults_keep_the_local_no_tls_topology_usable()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(WithCredentials(), isDevelopment: true);

        Assert.Equal("rabbitmq", settings.Host);
        Assert.Equal(5672, settings.Port);
        Assert.Equal("/", settings.VirtualHost);
        Assert.False(settings.Tls);
        Assert.Equal("rabbitmq", settings.TlsServerName);
        var factory = settings.CreateFactory();
        Assert.Equal("rabbitmq", factory.HostName);
        Assert.Equal("/", factory.VirtualHost);
        Assert.False(factory.Ssl.Enabled);
    }

    [Fact]
    public void Production_requires_an_explicit_host_and_virtual_host()
    {
        var missingHost = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:VirtualHost", "ride")), isDevelopment: false));
        Assert.Contains("Host", missingHost.Message);

        var missingVhost = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Host", "broker.internal"), ("Messaging:Tls", "true")),
            isDevelopment: false));
        Assert.Contains("VirtualHost", missingVhost.Message);
    }

    [Fact]
    public void Production_defaults_to_tls_on_the_tls_port_and_rejects_explicit_downgrade()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Host", "broker.internal"), ("Messaging:VirtualHost", "ride")),
            isDevelopment: false);
        Assert.True(settings.Tls);
        Assert.Equal(5671, settings.Port);
        Assert.Equal("broker.internal", settings.TlsServerName);

        var downgraded = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(
                ("Messaging:Host", "broker.internal"),
                ("Messaging:VirtualHost", "ride"),
                ("Messaging:Tls", "false")),
            isDevelopment: false));
        Assert.Contains("requires TLS", downgraded.Message);
    }

    [Fact]
    public void Production_factory_applies_vhost_tls_and_the_expected_server_name()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(
                ("Messaging:Host", "broker.internal"),
                ("Messaging:Port", "5671"),
                ("Messaging:VirtualHost", "ride-prod"),
                ("Messaging:TlsServerName", "rabbitmq.prod.internal")),
            isDevelopment: false);

        var factory = settings.CreateFactory();

        Assert.Equal("broker.internal", factory.HostName);
        Assert.Equal(5671, factory.Port);
        Assert.Equal("ride-prod", factory.VirtualHost);
        Assert.True(factory.Ssl.Enabled);
        Assert.Equal("rabbitmq.prod.internal", factory.Ssl.ServerName);
        Assert.False(factory.AutomaticRecoveryEnabled);
        Assert.DoesNotContain("not-a-real-secret", settings.ToString(), StringComparison.Ordinal);
    }

    [Fact]
    public void Development_may_explicitly_disable_tls_but_still_requires_credentials()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Tls", "false")), isDevelopment: true);
        Assert.False(settings.Tls);
        Assert.Equal(5672, settings.Port);

        var missingUser = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            Configuration(("Messaging:Password", "pw")), isDevelopment: true));
        Assert.Contains("user", missingUser.Message, StringComparison.OrdinalIgnoreCase);
        var missingPassword = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            Configuration(("Messaging:Username", "ride")), isDevelopment: true));
        Assert.Contains("credential", missingPassword.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void Multiple_endpoints_use_per_endpoint_ports_and_the_expected_set()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Hosts", "broker-a:5673, broker-b:5674,broker-c")),
            isDevelopment: true);

        Assert.Equal(3, settings.Endpoints.Count);
        Assert.Equal("broker-a", settings.Host);
        Assert.Equal(5673, settings.Port);
        Assert.Contains(new BrokerEndpoint("broker-c", 5672), settings.Endpoints);
        var factory = settings.CreateFactory();
        Assert.Equal("broker-a", factory.HostName);
        Assert.Equal(5673, factory.Port);
        var resolved = factory.EndpointResolverFactory!([]).All().ToArray();
        Assert.Equal(3, resolved.Length);
        Assert.Contains(resolved, endpoint => endpoint.HostName == "broker-b" && endpoint.Port == 5674);
        Assert.Contains(resolved, endpoint => endpoint.HostName == "broker-c" && endpoint.Port == 5672);
        Assert.DoesNotContain("not-a-real-secret", settings.ToString(), StringComparison.Ordinal);
    }

    [Fact]
    public void Single_endpoint_factory_is_pinned_without_the_multi_endpoint_resolver()
    {
        var settings = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Hosts", "broker-a:5673,broker-b:5674")),
            isDevelopment: true);

        var factory = settings.CreateFactory(new BrokerEndpoint("broker-b", 5674));

        Assert.Equal("broker-b", factory.HostName);
        Assert.Equal(5674, factory.Port);
        Assert.Equal("/", factory.VirtualHost);
        Assert.False(factory.AutomaticRecoveryEnabled);
    }

    [Fact]
    public void Duplicate_or_malformed_ha_endpoints_are_rejected()
    {
        var duplicate = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(("Messaging:Hosts", "broker-a:5672,broker-a:5672")), isDevelopment: true));
        Assert.Contains("repeat", duplicate.Message, StringComparison.OrdinalIgnoreCase);

        foreach (var malformed in new[] { "amqp://broker-a", "broker-a:not-a-port", "broker-a:70000", "[::1]:5672" })
        {
            Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
                WithCredentials(("Messaging:Hosts", malformed)), isDevelopment: true));
        }
    }

    [Fact]
    public void Multi_endpoint_tls_requires_an_explicit_server_name()
    {
        var error = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(
                ("Messaging:Hosts", "broker-a:5671,broker-b:5671"),
                ("Messaging:VirtualHost", "ride")),
            isDevelopment: false));
        Assert.Contains("TlsServerName", error.Message);

        var configured = RabbitBrokerSettings.FromConfiguration(
            WithCredentials(
                ("Messaging:Hosts", "broker-a:5671,broker-b:5671"),
                ("Messaging:VirtualHost", "ride"),
                ("Messaging:TlsServerName", "rabbitmq.prod.internal")),
            isDevelopment: false);
        Assert.Equal("rabbitmq.prod.internal", configured.TlsServerName);
        Assert.True(configured.CreateFactory().Ssl.Enabled);
    }

    [Fact]
    public void Configured_tls_ca_file_must_exist()
    {
        var missing = Path.Combine(Path.GetTempPath(), "missing-" + Guid.NewGuid().ToString("N") + ".pem");
        var error = Assert.Throws<InvalidOperationException>(() => RabbitBrokerSettings.FromConfiguration(
            WithCredentials(
                ("Messaging:Host", "broker.internal"),
                ("Messaging:VirtualHost", "ride"),
                ("Messaging:TlsCaFile", missing)),
            isDevelopment: false));
        Assert.Contains("TlsCaFile", error.Message);
    }
}
