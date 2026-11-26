using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;

namespace Notification;

/// <summary>
/// Mints FCM OAuth access tokens from a Google service-account JSON. The
/// assertion is signed locally with RS256 and exchanged at the service
/// account's token endpoint. Tokens are cached until shortly before expiry;
/// the service-account file is re-read on every refresh so key rotation is
/// picked up without a restart. No credential value is logged or exposed.
/// </summary>
public sealed class ServiceAccountFcmAccessTokenProvider(
    HttpClient client,
    string serviceAccountFile,
    TimeProvider? clock = null) : IFcmAccessTokenProvider
{
    public const string FcmScope = "https://www.googleapis.com/auth/firebase.messaging";
    private const string DefaultTokenUri = "https://oauth2.googleapis.com/token";
    private static readonly TimeSpan RefreshSkew = TimeSpan.FromSeconds(60);
    private static readonly JsonSerializerOptions JsonOptions = new() { PropertyNameCaseInsensitive = true };

    private readonly TimeProvider _clock = clock ?? TimeProvider.System;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private string? _cachedToken;
    private DateTimeOffset _refreshAt;

    public async Task<string> GetAccessTokenAsync(CancellationToken ct)
    {
        // The gate also provides single-flight refresh: concurrent sends wait
        // for one exchange instead of minting a token each.
        await _gate.WaitAsync(ct);
        try
        {
            var now = _clock.GetUtcNow();
            if (_cachedToken is not null && now < _refreshAt) return _cachedToken;

            var account = await ReadAccountAsync(ct);
            var assertion = CreateAssertion(account, now);
            var (token, lifetimeSeconds) = await ExchangeAsync(account.TokenUri!, assertion, ct);
            _cachedToken = token;
            _refreshAt = now.AddSeconds(Math.Max(1, lifetimeSeconds - RefreshSkew.TotalSeconds));
            return token;
        }
        finally { _gate.Release(); }
    }

    private async Task<ServiceAccount> ReadAccountAsync(CancellationToken ct)
    {
        byte[] json;
        try { json = await File.ReadAllBytesAsync(serviceAccountFile, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
        {
            throw new FcmCredentialException("FCM service account file is unavailable.", ex);
        }

        ServiceAccount? account;
        try { account = JsonSerializer.Deserialize<ServiceAccount>(json, JsonOptions); }
        catch (JsonException ex) { throw new FcmCredentialException("FCM service account file is invalid.", ex); }

        if (account is null || string.IsNullOrWhiteSpace(account.ClientEmail) ||
            string.IsNullOrWhiteSpace(account.PrivateKey))
            throw new FcmCredentialException("FCM service account file is invalid.");

        var tokenUri = string.IsNullOrWhiteSpace(account.TokenUri) ? DefaultTokenUri : account.TokenUri!;
        if (!Uri.TryCreate(tokenUri, UriKind.Absolute, out var uri) || uri.Scheme != Uri.UriSchemeHttps)
            throw new FcmCredentialException("FCM service account token URI is invalid.");

        return account with { TokenUri = tokenUri };
    }

    private static string CreateAssertion(ServiceAccount account, DateTimeOffset now)
    {
        using var rsa = RSA.Create();
        try { rsa.ImportFromPem(account.PrivateKey); }
        catch (Exception ex) when (ex is ArgumentException or CryptographicException)
        {
            throw new FcmCredentialException("FCM service account private key is invalid.", ex);
        }
        if (rsa.KeySize < 2048)
            throw new FcmCredentialException("FCM service account private key is too small.");

        var descriptor = new SecurityTokenDescriptor
        {
            Issuer = account.ClientEmail,
            Audience = account.TokenUri,
            Claims = new Dictionary<string, object> { ["scope"] = FcmScope },
            IssuedAt = now.UtcDateTime,
            NotBefore = now.UtcDateTime,
            Expires = now.AddHours(1).UtcDateTime,
            SigningCredentials = new SigningCredentials(
                new RsaSecurityKey(rsa)
                {
                    // The RSA instance is scoped to this assertion; never let
                    // the library cache a signing provider that would keep a
                    // disposed key alive across rotations.
                    CryptoProviderFactory = new CryptoProviderFactory { CacheSignatureProviders = false }
                },
                SecurityAlgorithms.RsaSha256)
        };
        return new JsonWebTokenHandler().CreateToken(descriptor);
    }

    private async Task<(string Token, int LifetimeSeconds)> ExchangeAsync(
        string tokenUri, string assertion, CancellationToken ct)
    {
        using var content = new FormUrlEncodedContent(new Dictionary<string, string>
        {
            ["grant_type"] = "urn:ietf:params:oauth:grant-type:jwt-bearer",
            ["assertion"] = assertion
        });

        HttpResponseMessage response;
        try { response = await client.PostAsync(tokenUri, content, ct); }
        catch (OperationCanceledException ex) when (!ct.IsCancellationRequested)
        {
            throw new FcmCredentialException("FCM OAuth token request timed out.", ex);
        }
        catch (HttpRequestException ex)
        {
            throw new FcmCredentialException("FCM OAuth token endpoint is unavailable.", ex);
        }

        using (response)
        {
            if (!response.IsSuccessStatusCode)
                throw new FcmCredentialException(
                    $"FCM OAuth token endpoint returned {(int)response.StatusCode}.");

            try
            {
                using var body = await JsonDocument.ParseAsync(
                    await response.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
                var root = body.RootElement;
                if (!root.TryGetProperty("access_token", out var tokenElement) ||
                    tokenElement.ValueKind != JsonValueKind.String ||
                    string.IsNullOrWhiteSpace(tokenElement.GetString()))
                    throw new FcmCredentialException("FCM OAuth token response is invalid.");

                var lifetimeSeconds = 3600;
                if (root.TryGetProperty("expires_in", out var expiresElement))
                {
                    if (!expiresElement.TryGetInt32(out var seconds) || seconds <= 0)
                        throw new FcmCredentialException("FCM OAuth token response is invalid.");
                    // Never cache beyond one hour even if the endpoint claims otherwise.
                    lifetimeSeconds = Math.Min(seconds, 3600);
                }

                return (tokenElement.GetString()!.Trim(), lifetimeSeconds);
            }
            catch (JsonException ex)
            {
                throw new FcmCredentialException("FCM OAuth token response is invalid.", ex);
            }
        }
    }

    private sealed record ServiceAccount
    {
        [JsonPropertyName("client_email")] public string? ClientEmail { get; init; }
        [JsonPropertyName("private_key")] public string? PrivateKey { get; init; }
        [JsonPropertyName("token_uri")] public string? TokenUri { get; init; }
    }
}
