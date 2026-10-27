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
/// </summary>
public sealed class RabbitBrokerSettings
{
    private RabbitBrokerSettings(string host, int port, string virtualHost, string userName,
        string password, bool tls, string tlsServerName, string? tlsCaFile)
    {
        Host = host;
        Port = port;
        VirtualHost = virtualHost;
        UserName = userName;
        Password = password;
        Tls = tls;
        TlsServerName = tlsServerName;
        TlsCaFile = tlsCaFile;
    }

    public string Host { get; }
    public int Port { get; }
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
        if (string.IsNullOrWhiteSpace(host))
        {
            if (!isDevelopment)
                throw new InvalidOperationException("Messaging:Host is required outside Development.");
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
        var port = string.IsNullOrWhiteSpace(portSetting)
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

        var tlsServerName = configuration["Messaging:TlsServerName"];
        if (string.IsNullOrWhiteSpace(tlsServerName)) tlsServerName = host;

        var tlsCaFile = configuration["Messaging:TlsCaFile"];
        if (tls && !string.IsNullOrWhiteSpace(tlsCaFile) && !File.Exists(tlsCaFile))
            throw new InvalidOperationException(
                "Messaging:TlsCaFile must point to a readable PEM certificate when configured.");

        return new RabbitBrokerSettings(host.Trim(), port, virtualHost, userName, password,
            tls, tlsServerName, string.IsNullOrWhiteSpace(tlsCaFile) ? null : tlsCaFile);
    }

    public ConnectionFactory CreateFactory()
    {
        var factory = new ConnectionFactory
        {
            HostName = Host,
            Port = Port,
            VirtualHost = VirtualHost,
            UserName = UserName,
            Password = Password,
            AutomaticRecoveryEnabled = false
        };
        if (Tls)
        {
            var ssl = new SslOption { Enabled = true, ServerName = TlsServerName };
            if (TlsCaFile is not null)
                ssl.CertificateValidationCallback = ValidateAgainstConfiguredCa(TlsCaFile);
            factory.Ssl = ssl;
        }
        return factory;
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
        $"RabbitBroker(host={Host}, port={Port}, vhost={VirtualHost}, tls={Tls}, serverName={TlsServerName})";
}
