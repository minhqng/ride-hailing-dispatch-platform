using System.Net.Security;
using System.Security.Cryptography.X509Certificates;
using Microsoft.Extensions.Configuration;
using RabbitMQ.Client;

namespace RideHailing.Messaging;

/// <summary>
/// One broker-connection contract shared by the Trip, Payment and Driver
/// workers. Parsing the documented settings once prevents virtual-host, TLS
/// and server-name handling from drifting between services.
///
/// Production fails closed: host, vhost, credentials and TLS are required.
/// Development keeps the local Compose topology usable without TLS but still
/// requires credentials; the host and vhost fall back only there.
///
/// An optional comma-separated <c>Messaging:Hosts</c> list (for example
/// <c>rabbitmq-1:5672,rabbitmq-2:5672,rabbitmq-3:5672</c>) adds a
/// reproducibility-only broker-HA endpoint list. The process still reconnects
/// through its own bounded host loop because automatic recovery is disabled;
/// a broker endpoint list is not whole-system HA and does not replace durable
/// business recovery.
/// </summary>
public sealed class RabbitBrokerSettings
{
    private RabbitBrokerSettings(IReadOnlyList<BrokerEndpoint> endpoints, string virtualHost,
        string userName, string password, bool tls, string tlsServerName, string? tlsCaFile)
    {
        Endpoints = endpoints;
        VirtualHost = virtualHost;
        UserName = userName;
        Password = password;
        Tls = tls;
        TlsServerName = tlsServerName;
        TlsCaFile = tlsCaFile;
    }

    public IReadOnlyList<BrokerEndpoint> Endpoints { get; }

    /// <summary>First configured endpoint, retained for existing diagnostics.</summary>
    public string Host => Endpoints[0].Host;
    public int Port => Endpoints[0].Port;
    public string VirtualHost { get; }
    public string UserName { get; }
    public bool Tls { get; }
    public string TlsServerName { get; }
    private string Password { get; }
    private string? TlsCaFile { get; }

    public static RabbitBrokerSettings FromConfiguration(IConfiguration configuration, bool isDevelopment)
    {
        ArgumentNullException.ThrowIfNull(configuration);

        var host = configuration["Messaging:Host"];
        if (string.IsNullOrWhiteSpace(host) && string.IsNullOrWhiteSpace(configuration["Messaging:Hosts"]))
        {
            if (!isDevelopment)
                throw new InvalidOperationException("Messaging:Host or Messaging:Hosts is required outside Development.");
            host = "rabbitmq";
        }

        var tlsSetting = configuration["Messaging:Tls"];
        var tls = string.IsNullOrWhiteSpace(tlsSetting)
            ? !isDevelopment
            : bool.TryParse(tlsSetting, out var configuredTls)
                ? configuredTls
                : throw new InvalidOperationException("Messaging:Tls must be 'true' or 'false'.");
        if (!isDevelopment && !tls)
            throw new InvalidOperationException(
                "The production broker connection requires TLS (Messaging:Tls=true).");

        var portSetting = configuration["Messaging:Port"];
        var defaultPort = string.IsNullOrWhiteSpace(portSetting)
            ? (tls ? 5671 : 5672)
            : int.TryParse(portSetting, out var configuredPort) && configuredPort is > 0 and <= 65535
                ? configuredPort
                : throw new InvalidOperationException("Messaging:Port must be a valid TCP port.");

        var virtualHost = configuration["Messaging:VirtualHost"];
        if (string.IsNullOrWhiteSpace(virtualHost))
        {
            if (!isDevelopment)
                throw new InvalidOperationException(
                    "Messaging:VirtualHost is required outside Development.");
            virtualHost = "/";
        }

        var userName = configuration["Messaging:Username"];
        if (string.IsNullOrWhiteSpace(userName))
            throw new InvalidOperationException("Broker user required.");
        var password = configuration["Messaging:Password"]
            ?? throw new InvalidOperationException("Broker credential required.");

        var endpoints = ParseEndpoints(configuration["Messaging:Hosts"], host, defaultPort);
        var explicitTlsServerName = configuration["Messaging:TlsServerName"];
        if (tls && endpoints.Count > 1 && string.IsNullOrWhiteSpace(explicitTlsServerName))
            throw new InvalidOperationException(
                "Messaging:TlsServerName must be explicit when multiple TLS broker endpoints are configured.");
        var tlsServerName = string.IsNullOrWhiteSpace(explicitTlsServerName) ? endpoints[0].Host : explicitTlsServerName;

        var tlsCaFile = configuration["Messaging:TlsCaFile"];
        if (tls && !string.IsNullOrWhiteSpace(tlsCaFile) && !File.Exists(tlsCaFile))
            throw new InvalidOperationException(
                "Messaging:TlsCaFile must point to a readable PEM certificate when configured.");

        return new RabbitBrokerSettings(endpoints, virtualHost.Trim(), userName, password,
            tls, tlsServerName.Trim(), string.IsNullOrWhiteSpace(tlsCaFile) ? null : tlsCaFile);
    }

    private static IReadOnlyList<BrokerEndpoint> ParseEndpoints(string? hosts, string? host, int defaultPort)
    {
        if (string.IsNullOrWhiteSpace(hosts))
            return [new BrokerEndpoint(host!.Trim(), defaultPort)];

        var endpoints = new List<BrokerEndpoint>();
        foreach (var raw in hosts.Split(',', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
        {
            if (raw.Contains("://", StringComparison.Ordinal) || raw.Contains('/', StringComparison.Ordinal))
                throw new InvalidOperationException("Messaging:Hosts entries must be host or host:port, not a URI.");

            var separator = raw.LastIndexOf(':');
            string endpointHost;
            int endpointPort;
            if (separator < 0)
            {
                endpointHost = raw;
                endpointPort = defaultPort;
            }
            else
            {
                endpointHost = raw[..separator];
                var portText = raw[(separator + 1)..];
                if (!int.TryParse(portText, out endpointPort) || endpointPort is <= 0 or > 65535)
                    throw new InvalidOperationException("Messaging:Hosts entries must use a valid TCP port.");
            }

            if (string.IsNullOrWhiteSpace(endpointHost) ||
                endpointHost.Any(char.IsWhiteSpace) ||
                endpointHost.Any(c => c is '[' or ']'))
                throw new InvalidOperationException("Messaging:Hosts entries must use a plain host name or IPv4 address.");

            if (endpoints.Any(existing =>
                    string.Equals(existing.Host, endpointHost, StringComparison.OrdinalIgnoreCase) &&
                    existing.Port == endpointPort))
                throw new InvalidOperationException("Messaging:Hosts must not repeat an endpoint.");
            endpoints.Add(new BrokerEndpoint(endpointHost, endpointPort));
        }

        if (endpoints.Count == 0)
            throw new InvalidOperationException("Messaging:Hosts must contain at least one endpoint.");
        return endpoints;
    }

    public ConnectionFactory CreateFactory()
    {
        var factory = CreateBaseFactory(Endpoints[0]);
        if (Endpoints.Count == 1)
            return factory;

        // The official client endpoint resolver tries the supplied endpoints in
        // a shuffled order on each new connection. The host-level bounded
        // reconnect loop decides when to create the next connection; this list
        // only removes the single-DNS-name dependency.
        var ssl = BuildSslOption();
        var endpoints = Endpoints
            .Select(endpoint => new AmqpTcpEndpoint(endpoint.Host, endpoint.Port, ssl))
            .ToArray();
        factory.EndpointResolverFactory = _ => new DefaultEndpointResolver(endpoints);
        return factory;
    }

    /// <summary>
    /// A factory pinned to exactly one configured endpoint. A bounded host loop
    /// uses this to try endpoints in sequence: the client's multi-endpoint
    /// resolver can keep waiting on an unreachable endpoint instead of moving
    /// to a healthy one, which is unacceptable during an outage.
    /// </summary>
    public ConnectionFactory CreateFactory(BrokerEndpoint endpoint)
    {
        return CreateBaseFactory(endpoint);
    }

    private ConnectionFactory CreateBaseFactory(BrokerEndpoint endpoint)
    {
        var factory = new ConnectionFactory
        {
            HostName = endpoint.Host,
            Port = endpoint.Port,
            VirtualHost = VirtualHost,
            UserName = UserName,
            Password = Password,
            AutomaticRecoveryEnabled = false
        };
        factory.Ssl = BuildSslOption();
        return factory;
    }

    private SslOption BuildSslOption()
    {
        var ssl = new SslOption { Enabled = Tls, ServerName = TlsServerName };
        if (Tls && TlsCaFile is not null)
            ssl.CertificateValidationCallback = ValidateAgainstConfiguredCa(TlsCaFile);
        return ssl;
    }

    /// <summary>
    /// Trusts exactly the configured private CA instead of the system store.
    /// This is certificate pinning, not a bypass: the server name is still
    /// enforced by SslStream and the chain must build to the configured root.
    /// </summary>
    private static RemoteCertificateValidationCallback ValidateAgainstConfiguredCa(string caFile)
    {
        var authority = X509Certificate2.CreateFromPem(File.ReadAllText(caFile));
        return (_, certificate, _, errors) =>
        {
            if (certificate is null) return false;
            if ((errors & SslPolicyErrors.RemoteCertificateNameMismatch) != 0) return false;
            using var chain = new X509Chain();
            chain.ChainPolicy.TrustMode = X509ChainTrustMode.CustomRootTrust;
            chain.ChainPolicy.CustomTrustStore.Add(authority);
            chain.ChainPolicy.RevocationMode = X509RevocationMode.NoCheck;
            chain.ChainPolicy.VerificationFlags = X509VerificationFlags.NoFlag;
            using var server = certificate as X509Certificate2 ?? new X509Certificate2(certificate);
            return chain.Build(server);
        };
    }

    // Credentials are never part of a rendered diagnostic.
    public override string ToString() =>
        $"RabbitBroker(endpoints={string.Join(',', Endpoints.Select(endpoint => $"{endpoint.Host}:{endpoint.Port}"))}, " +
        $"vhost={VirtualHost}, tls={Tls}, serverName={TlsServerName})";
}

public readonly record struct BrokerEndpoint(string Host, int Port)
{
    public override string ToString() => $"{Host}:{Port}";
}
