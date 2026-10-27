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
