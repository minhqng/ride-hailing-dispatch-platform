using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Configuration;
using Notification;

namespace Notification.Tests;

public sealed class FcmAccessTokenProviderTests
{
    private const string TokenUri = "https://oauth2.googleapis.com/token";
    private const string ClientEmail = "fcm@test-project.iam.gserviceaccount.com";

    [Fact]
    public void Service_account_is_preferred_when_both_sources_are_configured()
    {
        var configuration = Config(
            ("Fcm:ServiceAccountFile", "/run/secrets/fcm/service-account.json"),
            ("Fcm:AccessTokenFile", "/run/secrets/fcm/access-token"));
        using var client = new HttpClient(new NoNetworkHandler());

        var provider = FcmAccessTokenProviderFactory.Create(configuration, client);

        Assert.IsType<ServiceAccountFcmAccessTokenProvider>(provider);
    }

    [Fact]
    public void Access_token_file_remains_the_fallback()
    {
        var configuration = Config(("Fcm:AccessTokenFile", "/run/secrets/fcm/access-token"));
        using var client = new HttpClient(new NoNetworkHandler());

        var provider = FcmAccessTokenProviderFactory.Create(configuration, client);

        Assert.IsType<AccessTokenFileFcmAccessTokenProvider>(provider);
    }

    [Fact]
    public void Missing_credentials_fail_configuration()
    {
        using var client = new HttpClient(new NoNetworkHandler());

        var error = Assert.Throws<InvalidOperationException>(() =>
            FcmAccessTokenProviderFactory.Create(Config(), client, environment: _ => null));

        Assert.Contains("Fcm:ServiceAccountFile", error.Message);
        Assert.DoesNotContain("private", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void Exact_service_account_environment_variable_is_supported()
    {
        using var client = new HttpClient(new NoNetworkHandler());

        var provider = FcmAccessTokenProviderFactory.Create(
            Config(), client,
            environment: name => name == "FCM_SERVICE_ACCOUNT_FILE"
                ? "/run/secrets/fcm/service-account.json"
                : null);

        Assert.IsType<ServiceAccountFcmAccessTokenProvider>(provider);
    }

    [Fact]
    public async Task Caches_token_and_refreshes_before_expiry()
    {
        using var account = new ServiceAccountFixture();
        var clock = new ManualTimeProvider(new DateTimeOffset(2026, 11, 27, 0, 0, 0, TimeSpan.Zero));
        var handler = new TokenEndpointHandler { ExpiresIn = 3600 };
        using var client = new HttpClient(handler);
        var provider = new ServiceAccountFcmAccessTokenProvider(client, account.Path, clock);

        Assert.Equal("access-token-1", await provider.GetAccessTokenAsync(default));
        clock.Advance(TimeSpan.FromSeconds(3539));
        Assert.Equal("access-token-1", await provider.GetAccessTokenAsync(default));
        Assert.Equal(1, handler.Calls);

        // Service-account tokens are refreshed 60 seconds before expiry.
        clock.Advance(TimeSpan.FromSeconds(1));
        Assert.Equal("access-token-2", await provider.GetAccessTokenAsync(default));
        Assert.Equal(2, handler.Calls);
        Assert.All(handler.Assertions, assertion => AssertValidAssertion(assertion, account));
    }

    [Fact]
    public async Task Concurrent_sends_share_one_token_exchange()
    {
        using var account = new ServiceAccountFixture();
        var handler = new TokenEndpointHandler();
        using var client = new HttpClient(handler);
        var provider = new ServiceAccountFcmAccessTokenProvider(client, account.Path,
            new ManualTimeProvider(new DateTimeOffset(2026, 11, 27, 0, 0, 0, TimeSpan.Zero)));

        var tokens = await Task.WhenAll(Enumerable.Range(0, 8)
            .Select(_ => provider.GetAccessTokenAsync(default)));

        Assert.Equal(1, handler.Calls);
        Assert.All(tokens, token => Assert.Equal("access-token-1", token));
    }

    [Fact]
    public async Task Missing_service_account_file_fails_closed()
    {
        var missing = Path.Combine(Path.GetTempPath(), "fcm-missing-" + Guid.NewGuid().ToString("N") + ".json");
        var provider = new ServiceAccountFcmAccessTokenProvider(
            new HttpClient(new NoNetworkHandler()), missing,
            new ManualTimeProvider(DateTimeOffset.UtcNow));

        var error = await Assert.ThrowsAsync<FcmCredentialException>(() =>
            provider.GetAccessTokenAsync(default));

        Assert.DoesNotContain(missing, error.Message);
        Assert.DoesNotContain("PRIVATE KEY", error.Message);
    }

    [Fact]
    public async Task Invalid_service_account_file_fails_closed_without_network()
    {
        var path = Path.Combine(Path.GetTempPath(), "fcm-invalid-" + Guid.NewGuid().ToString("N") + ".json");
        await File.WriteAllTextAsync(path, "{\"client_email\":\"not-a-service-account\"}");
        try
        {
            var provider = new ServiceAccountFcmAccessTokenProvider(
                new HttpClient(new NoNetworkHandler()), path,
                new ManualTimeProvider(DateTimeOffset.UtcNow));

            await Assert.ThrowsAsync<FcmCredentialException>(() => provider.GetAccessTokenAsync(default));
        }
        finally { File.Delete(path); }
    }

    [Fact]
    public async Task Token_endpoint_failure_is_retryable_and_does_not_expose_response_body()
    {
        using var account = new ServiceAccountFixture();
        var handler = new TokenEndpointHandler { Status = HttpStatusCode.BadRequest };
        using var client = new HttpClient(handler);
        var provider = new ServiceAccountFcmAccessTokenProvider(client, account.Path,
            new ManualTimeProvider(DateTimeOffset.UtcNow));

        var error = await Assert.ThrowsAsync<FcmCredentialException>(() =>
            provider.GetAccessTokenAsync(default));

        Assert.Contains("400", error.Message);
        Assert.DoesNotContain("invalid_grant", error.Message);
        Assert.DoesNotContain("PRIVATE KEY", error.Message);
    }

    [Fact]
    public async Task Missing_access_token_file_is_a_retryable_send_without_an_fcm_request()
    {
        var missing = Path.Combine(Path.GetTempPath(), "fcm-token-" + Guid.NewGuid().ToString("N"));
        var provider = new AccessTokenFileFcmAccessTokenProvider(missing);
        var handler = new RecordingFcmHandler();
        var sender = new FcmSender(new HttpClient(handler), "test-project", provider);
        var signal = new NotificationSignal(Guid.NewGuid(), "private-account", "Trip",
            Guid.NewGuid().ToString("D"), "TripChanged");

        Assert.Equal(SendOutcome.Retryable, await sender.SendAsync("device-token", signal, default));
        Assert.Equal(0, handler.Calls);
    }

    [Fact]
    public async Task Missing_service_account_file_is_a_retryable_send_without_an_fcm_request()
    {
        var missing = Path.Combine(Path.GetTempPath(), "fcm-sa-missing-" + Guid.NewGuid().ToString("N") + ".json");
        var provider = new ServiceAccountFcmAccessTokenProvider(
            new HttpClient(new NoNetworkHandler()), missing,
            new ManualTimeProvider(DateTimeOffset.UtcNow));
        var handler = new RecordingFcmHandler();
        var sender = new FcmSender(new HttpClient(handler), "test-project", provider);
        var signal = new NotificationSignal(Guid.NewGuid(), "private-account", "Trip",
            Guid.NewGuid().ToString("D"), "TripChanged");

        Assert.Equal(SendOutcome.Retryable, await sender.SendAsync("device-token", signal, default));
        Assert.Equal(0, handler.Calls);
    }

    [Fact]
    public async Task Cancelled_caller_is_not_reported_as_a_credential_failure()
    {
        using var account = new ServiceAccountFixture();
        var handler = new TokenEndpointHandler();
        using var client = new HttpClient(handler);
        var provider = new ServiceAccountFcmAccessTokenProvider(client, account.Path,
            new ManualTimeProvider(DateTimeOffset.UtcNow));
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            provider.GetAccessTokenAsync(cancellation.Token));
        Assert.Equal(0, handler.Calls);
    }

    private static IConfiguration Config(params (string Key, string? Value)[] values) =>
        new ConfigurationBuilder()
            .AddInMemoryCollection(values.ToDictionary(value => value.Key, value => value.Value))
            .Build();

    private static void AssertValidAssertion(string assertion, ServiceAccountFixture account)
    {
        var parts = assertion.Split('.');
        Assert.Equal(3, parts.Length);

        using var header = JsonDocument.Parse(Base64UrlDecode(parts[0]));
        Assert.Equal("RS256", header.RootElement.GetProperty("alg").GetString());

        using var payload = JsonDocument.Parse(Base64UrlDecode(parts[1]));
        Assert.Equal(ClientEmail, payload.RootElement.GetProperty("iss").GetString());
        Assert.Equal(TokenUri, payload.RootElement.GetProperty("aud").GetString());
        Assert.Equal(ServiceAccountFcmAccessTokenProvider.FcmScope,
            payload.RootElement.GetProperty("scope").GetString());
        var issuedAt = payload.RootElement.GetProperty("iat").GetInt64();
        var expires = payload.RootElement.GetProperty("exp").GetInt64();
        Assert.InRange(expires - issuedAt, 1, 3600);

        var signature = Base64UrlDecode(parts[2]);
        Assert.True(account.PublicKey.VerifyData(
            Encoding.ASCII.GetBytes(parts[0] + "." + parts[1]), signature,
            HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1));
    }

    private static byte[] Base64UrlDecode(string value)
    {
        var base64 = value.Replace('-', '+').Replace('_', '/');
        base64 = (base64.Length % 4) switch { 2 => base64 + "==", 3 => base64 + "=", _ => base64 };
        return Convert.FromBase64String(base64);
    }

    private sealed class ManualTimeProvider(DateTimeOffset start) : TimeProvider
    {
        private DateTimeOffset _now = start;
        public override DateTimeOffset GetUtcNow() => _now;
        public void Advance(TimeSpan by) => _now += by;
    }

    private sealed class NoNetworkHandler : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken) =>
            throw new InvalidOperationException("No network is expected in this test.");
    }

    private sealed class RecordingFcmHandler : HttpMessageHandler
    {
        public int Calls { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Calls++;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent("{}", Encoding.UTF8, "application/json")
            });
        }
    }

    private sealed class TokenEndpointHandler : HttpMessageHandler
    {
        public int Calls { get; private set; }
        public List<string> Assertions { get; } = [];
        public HttpStatusCode Status { get; init; } = HttpStatusCode.OK;
        public int ExpiresIn { get; init; } = 3600;

        protected override async Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Calls++;
            Assert.Equal(HttpMethod.Post, request.Method);
            Assert.Equal(TokenUri, request.RequestUri!.ToString());
            var body = await request.Content!.ReadAsStringAsync(cancellationToken);
            var assertion = FormValue(body, "assertion");
            Assertions.Add(assertion);
            Assert.Equal("urn:ietf:params:oauth:grant-type:jwt-bearer", FormValue(body, "grant_type"));

            if (Status != HttpStatusCode.OK)
                return new HttpResponseMessage(Status)
                {
                    Content = new StringContent("{\"error\":\"invalid_grant\"}", Encoding.UTF8, "application/json")
                };

            return new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent(
                    JsonSerializer.Serialize(new
                    {
                        access_token = "access-token-" + Calls,
                        expires_in = ExpiresIn,
                        token_type = "Bearer"
                    }),
                    Encoding.UTF8, "application/json")
            };
        }

        private static string FormValue(string body, string key)
        {
            foreach (var pair in body.Split('&'))
            {
                var separator = pair.IndexOf('=');
                if (separator <= 0) continue;
                if (Uri.UnescapeDataString(pair[..separator]) == key)
                    return Uri.UnescapeDataString(pair[(separator + 1)..].Replace("+", " "));
            }
            throw new InvalidOperationException("Form value missing: " + key);
        }
    }

    private sealed class ServiceAccountFixture : IDisposable
    {
        public string Path { get; }
        public RSA PublicKey { get; }

        public ServiceAccountFixture()
        {
            using var rsa = RSA.Create(2048);
            PublicKey = RSA.Create();
            PublicKey.ImportFromPem(rsa.ExportSubjectPublicKeyInfoPem());

            var json = JsonSerializer.Serialize(new
            {
                type = "service_account",
                project_id = "test-project",
                private_key_id = "test-key",
                private_key = rsa.ExportPkcs8PrivateKeyPem(),
                client_email = ClientEmail,
                client_id = "1234567890",
                token_uri = TokenUri
            });

            Path = System.IO.Path.Combine(
                System.IO.Path.GetTempPath(),
                "fcm-service-account-" + Guid.NewGuid().ToString("N") + ".json");
            File.WriteAllText(Path, json);
        }

        public void Dispose()
        {
            PublicKey.Dispose();
            try { File.Delete(Path); } catch (IOException) { }
        }
    }
}
