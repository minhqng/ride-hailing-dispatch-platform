using System.Collections.Concurrent;
using System.Globalization;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;
using RideHailing.Security;

namespace Identity;

/// <summary>
/// Development-only identity demo. This is deliberately not a production
/// identity provider: accounts come from configuration, the password is a
/// single shared demo secret supplied by the environment, and sessions live in
/// process memory. It is mapped only when the host environment is Development
/// AND Identity:DevelopmentDemo:Enabled is true.
/// </summary>
public sealed class DevelopmentIdentityOptions
{
    public const string SectionName = "Identity:DevelopmentDemo";

    public required string Issuer { get; init; }
    public required string Audience { get; init; }
    public required byte[] SigningKeyBytes { get; init; }
    public required byte[] DemoPasswordBytes { get; init; }
    public required IReadOnlyDictionary<string, DevelopmentDemoAccount> Accounts { get; init; }
    public int SessionLifetimeMinutes { get; init; } = 60;

    public static DevelopmentIdentityOptions FromConfiguration(IConfiguration configuration)
    {
        var issuer = configuration["Authentication:Issuer"];
        var audience = configuration["Authentication:Audience"];
        var signingKey = configuration["Authentication:SigningKey"];
        var password = configuration[$"{SectionName}:DemoPassword"];
        if (string.IsNullOrWhiteSpace(issuer) || string.IsNullOrWhiteSpace(audience) ||
            string.IsNullOrWhiteSpace(signingKey) || string.IsNullOrWhiteSpace(password))
            throw new InvalidOperationException(
                "Development identity demo requires Authentication:Issuer, Authentication:Audience, " +
                "Authentication:SigningKey and Identity:DevelopmentDemo:DemoPassword from configuration/environment.");
        if (Encoding.UTF8.GetByteCount(signingKey) < 32)
            throw new InvalidOperationException(
                "Development identity demo signing key must contain at least 32 bytes.");

        var configured = configuration.GetSection($"{SectionName}:Accounts").Get<DevelopmentDemoAccount[]>() ?? [];
        var accounts = new Dictionary<string, DevelopmentDemoAccount>(StringComparer.Ordinal);
        foreach (var account in configured)
        {
            if (string.IsNullOrWhiteSpace(account.AccountId) ||
                account.Role is not ("Rider" or "Driver"))
                throw new InvalidOperationException(
                    "Development identity demo accounts require a non-empty AccountId and Role Rider or Driver.");
            if (!accounts.TryAdd(account.AccountId, account))
                throw new InvalidOperationException(
                    $"Development identity demo account '{account.AccountId}' is configured more than once.");
        }
        if (accounts.Count == 0)
            throw new InvalidOperationException(
                "Development identity demo requires at least one configured demo account.");

        var lifetime = configuration.GetValue<int?>($"{SectionName}:SessionLifetimeMinutes") ?? 60;
        if (lifetime is < 1 or > 1440)
            throw new InvalidOperationException(
                "Development identity demo session lifetime must be between 1 and 1440 minutes.");

        return new DevelopmentIdentityOptions
        {
            Issuer = issuer,
            Audience = audience,
            SigningKeyBytes = Encoding.UTF8.GetBytes(signingKey),
            DemoPasswordBytes = Encoding.UTF8.GetBytes(password),
            Accounts = accounts,
            SessionLifetimeMinutes = lifetime
        };
    }

    public DevelopmentDemoAccount? FindAccount(string accountIdentifier) =>
        Accounts.TryGetValue(accountIdentifier, out var account) ? account : null;

    public bool PasswordMatches(string suppliedPassword)
    {
        // Compare fixed-size digests so the comparison neither branches on
        // content nor reveals the configured password length.
        var supplied = SHA256.HashData(Encoding.UTF8.GetBytes(suppliedPassword));
        var expected = SHA256.HashData(DemoPasswordBytes);
        return CryptographicOperations.FixedTimeEquals(supplied, expected);
    }

    public (string Token, DateTime ExpiresAt) IssueToken(
        DevelopmentDemoAccount account, string sessionId, DateTime now)
    {
        var expiresAt = now.AddMinutes(SessionLifetimeMinutes);
        var descriptor = new SecurityTokenDescriptor
        {
            Issuer = Issuer,
            Audience = Audience,
            IssuedAt = now,
            NotBefore = now,
            Expires = expiresAt,
            Claims = new Dictionary<string, object>
            {
                ["sub"] = account.AccountId,
                ["role"] = account.Role,
                ["jti"] = sessionId
            },
            SigningCredentials = new SigningCredentials(
                new SymmetricSecurityKey(SigningKeyBytes), SecurityAlgorithms.HmacSha256)
        };
        return (new JsonWebTokenHandler().CreateToken(descriptor), expiresAt);
    }
}

public sealed class DevelopmentDemoAccount
{
    public string AccountId { get; set; } = "";
    public string Role { get; set; } = "";
    public string DisplayName { get; set; } = "";
}

/// <summary>
/// In-memory revocation list for development sessions. A service restart
/// invalidates every issued token; that limitation is intentional for a demo.
/// </summary>
public sealed class DevelopmentSessionStore
{
    private readonly ConcurrentDictionary<string, DateTimeOffset> _active = new(StringComparer.Ordinal);

    public void Create(string sessionId, DateTimeOffset expiresAt)
    {
        RemoveExpired(DateTimeOffset.UtcNow);
        _active[sessionId] = expiresAt;
    }

    public bool IsActive(string sessionId, DateTimeOffset now) =>
        _active.TryGetValue(sessionId, out var expiresAt) && expiresAt > now;

    public void Revoke(string sessionId) => _active.TryRemove(sessionId, out _);

    private void RemoveExpired(DateTimeOffset now)
    {
        foreach (var entry in _active)
            if (entry.Value <= now) _active.TryRemove(entry.Key, out _);
    }
}

public static class DevelopmentIdentityEndpoints
{
    public sealed record LoginRequest(string? AccountIdentifier, string? Password);

    public static void MapDevelopmentIdentityEndpoints(this WebApplication app)
    {
        var group = app.MapGroup("/auth/demo").WithTags("DevelopmentOnly");

        group.MapPost("/login", (LoginRequest? request, DevelopmentIdentityOptions options,
            DevelopmentSessionStore sessions) =>
        {
            if (string.IsNullOrWhiteSpace(request?.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return Results.BadRequest(new
                {
                    code = "INVALID_REQUEST",
                    message = "accountIdentifier and password are required."
                });

            var account = options.FindAccount(request.AccountIdentifier);
            // Always perform the password comparison so unknown accounts and
            // wrong passwords have the same observable cost and response.
            var passwordMatches = options.PasswordMatches(request.Password);
            if (account is null || !passwordMatches)
                return Results.Json(new
                {
                    code = "INVALID_CREDENTIALS",
                    message = "The development demo account or password is invalid."
                }, statusCode: StatusCodes.Status401Unauthorized);

            var now = DateTime.UtcNow;
            var sessionId = Guid.NewGuid().ToString("N");
            var (token, expiresAt) = options.IssueToken(account, sessionId, now);
            sessions.Create(sessionId, new DateTimeOffset(expiresAt));
            return Results.Ok(new
            {
                accountId = account.AccountId,
                role = account.Role,
                sessionToken = token,
                expiresAt
            });
        });

        group.MapGet("/session", (ClaimsPrincipal user, DevelopmentSessionStore sessions) =>
        {
            var subject = RuntimeAuthentication.Subject(user);
            var sessionId = user.FindFirstValue("jti");
            if (subject is null || string.IsNullOrWhiteSpace(sessionId) ||
                !sessions.IsActive(sessionId, DateTimeOffset.UtcNow))
                return Unauthenticated();

            return Results.Ok(new
            {
                accountId = subject,
                role = user.FindFirstValue("role"),
                expiresAt = ExpiresAt(user)
            });
        }).RequireAuthorization();

        group.MapPost("/logout", (ClaimsPrincipal user, DevelopmentSessionStore sessions) =>
        {
            var subject = RuntimeAuthentication.Subject(user);
            var sessionId = user.FindFirstValue("jti");
            if (subject is null || string.IsNullOrWhiteSpace(sessionId))
                return Unauthenticated();

            // Logout is idempotent: a valid but already-revoked token still
            // reports success and leaves no active session behind.
            sessions.Revoke(sessionId);
            return Results.NoContent();
        }).RequireAuthorization();
    }

    private static IResult Unauthenticated() =>
        Results.Json(new
        {
            code = "UNAUTHENTICATED",
            message = "The development demo session is missing, expired or revoked."
        }, statusCode: StatusCodes.Status401Unauthorized);

    private static DateTime? ExpiresAt(ClaimsPrincipal user) =>
        long.TryParse(user.FindFirstValue("exp"), NumberStyles.None, CultureInfo.InvariantCulture,
            out var seconds)
            ? DateTimeOffset.FromUnixTimeSeconds(seconds).UtcDateTime
            : null;
}
