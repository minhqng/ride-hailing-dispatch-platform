using System.Security.Cryptography;
using System.Text;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;

namespace Identity;

/// <summary>
/// Production identity slice configuration. All secrets arrive from
/// configuration/environment; nothing here is committed. The guard fails
/// startup instead of issuing tokens that cannot be verified or protecting MFA
/// secrets with a placeholder key.
/// </summary>
public sealed class IdentityProductionOptions
{
    public const string SectionName = "Identity:Production";
    public const string AdminHeaderName = "X-Identity-Admin-Key";

    public required string Issuer { get; init; }
    public required string Audience { get; init; }
    public required byte[] SigningKeyBytes { get; init; }
    public required string AdminKey { get; init; }
    public required byte[] MfaEncryptionKey { get; init; }
    public required string MfaIssuer { get; init; }
    public int AccessTokenMinutes { get; init; } = 15;
    public int RefreshTokenDays { get; init; } = 30;
    public int PasswordIterations { get; init; } = IdentityPasswordHasher.DefaultIterations;

    public string ChallengeAudience => Audience + ":mfa-challenge";
    public TimeSpan AccessTokenLifetime => TimeSpan.FromMinutes(AccessTokenMinutes);
    public TimeSpan RefreshTokenLifetime => TimeSpan.FromDays(RefreshTokenDays);

    public static IdentityProductionOptions FromConfiguration(IConfiguration configuration)
    {
        var issuer = configuration["Authentication:Issuer"];
        var audience = configuration["Authentication:Audience"];
        var signingKey = configuration["Authentication:SigningKey"];
        var adminKey = configuration[$"{SectionName}:AdminKey"];
        var mfaKey = configuration[$"{SectionName}:MfaEncryptionKey"];

        if (string.IsNullOrWhiteSpace(issuer) || string.IsNullOrWhiteSpace(audience) ||
            string.IsNullOrWhiteSpace(signingKey))
            throw new InvalidOperationException(
                "Production identity requires Authentication:Issuer, Authentication:Audience and Authentication:SigningKey.");
        if (Encoding.UTF8.GetByteCount(signingKey) < 32)
            throw new InvalidOperationException("Authentication:SigningKey must contain at least 32 bytes.");
        if (string.IsNullOrWhiteSpace(adminKey) || adminKey.Length < 16)
            throw new InvalidOperationException(
                $"{SectionName}:AdminKey is required and must be at least 16 characters.");

        var accessMinutes = configuration.GetValue<int?>($"{SectionName}:AccessTokenMinutes") ?? 15;
        var refreshDays = configuration.GetValue<int?>($"{SectionName}:RefreshTokenDays") ?? 30;
        if (accessMinutes is < 1 or > 60)
            throw new InvalidOperationException(
                $"{SectionName}:AccessTokenMinutes must be between 1 and 60.");
        if (refreshDays is < 1 or > 90)
            throw new InvalidOperationException(
                $"{SectionName}:RefreshTokenDays must be between 1 and 90.");

        var iterations = configuration.GetValue<int?>($"{SectionName}:PasswordIterations")
                         ?? IdentityPasswordHasher.DefaultIterations;
        if (iterations is < IdentityPasswordHasher.MinimumIterations or > IdentityPasswordHasher.MaximumIterations)
            throw new InvalidOperationException(
                $"{SectionName}:PasswordIterations must be between " +
                $"{IdentityPasswordHasher.MinimumIterations} and {IdentityPasswordHasher.MaximumIterations}.");

        return new IdentityProductionOptions
        {
            Issuer = issuer,
            Audience = audience,
            SigningKeyBytes = Encoding.UTF8.GetBytes(signingKey),
            AdminKey = adminKey,
            MfaEncryptionKey = MfaSecretProtector.ParseKey(mfaKey),
            MfaIssuer = configuration[$"{SectionName}:MfaIssuer"] ?? issuer,
            AccessTokenMinutes = accessMinutes,
            RefreshTokenDays = refreshDays,
            PasswordIterations = iterations
        };
    }
}

public sealed record IssuedTokenPair(
    string AccessToken,
    DateTime AccessExpiresAt,
    string RefreshToken,
    DateTime RefreshTokenExpiresAt,
    Guid RefreshTokenId,
    string AccountId,
    string Role,
    bool DriverApproved);

public sealed record MfaChallengeToken(string Token, DateTime ExpiresAt);

public sealed class IdentityTokenService
{
    private static readonly TimeSpan ChallengeLifetime = TimeSpan.FromMinutes(5);
    private readonly IdentityProductionOptions _options;
    private readonly JsonWebTokenHandler _handler = new();
    private readonly SigningCredentials _credentials;

    public IdentityTokenService(IdentityProductionOptions options)
    {
        _options = options;
        _credentials = new SigningCredentials(
            new SymmetricSecurityKey(options.SigningKeyBytes), SecurityAlgorithms.HmacSha256);
    }

    public TimeSpan AccessTokenLifetime => _options.AccessTokenLifetime;
    public TimeSpan RefreshTokenLifetime => _options.RefreshTokenLifetime;

    public (string Token, DateTime ExpiresAt) CreateAccessToken(
        string accountId, string role, bool driverApproved, Guid refreshTokenId, DateTime now)
    {
        var expiresAt = now.Add(_options.AccessTokenLifetime);
        var descriptor = new SecurityTokenDescriptor
        {
            Issuer = _options.Issuer,
            Audience = _options.Audience,
            IssuedAt = now,
            NotBefore = now,
            Expires = expiresAt,
            Claims = new Dictionary<string, object>
            {
                ["sub"] = accountId,
                ["role"] = role,
                // Driver operations must gate on this claim. A pending Driver
                // can authenticate (to show the waiting state) but is not
                // approved to accept work.
                ["driverApproved"] = driverApproved,
                ["jti"] = Guid.NewGuid().ToString("N"),
                ["sid"] = refreshTokenId.ToString("N")
            },
            SigningCredentials = _credentials
        };
        return (_handler.CreateToken(descriptor), expiresAt);
    }

    public MfaChallengeToken CreateChallengeToken(string accountId, DateTime now)
    {
        var expiresAt = now.Add(ChallengeLifetime);
        var descriptor = new SecurityTokenDescriptor
        {
            Issuer = _options.Issuer,
            Audience = _options.ChallengeAudience,
            IssuedAt = now,
            NotBefore = now,
            Expires = expiresAt,
            Claims = new Dictionary<string, object>
            {
                ["sub"] = accountId,
                ["purpose"] = "mfa",
                ["jti"] = Guid.NewGuid().ToString("N")
            },
            SigningCredentials = _credentials
        };
        return new MfaChallengeToken(_handler.CreateToken(descriptor), expiresAt);
    }

    public async Task<ChallengeValidation?> ValidateChallengeTokenAsync(
        string? token, CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(token)) return null;

        var result = await _handler.ValidateTokenAsync(token, new TokenValidationParameters
        {
            ValidateIssuer = true,
            ValidIssuer = _options.Issuer,
            ValidateAudience = true,
            ValidAudience = _options.ChallengeAudience,
            ValidateIssuerSigningKey = true,
            IssuerSigningKey = new SymmetricSecurityKey(_options.SigningKeyBytes),
            ValidateLifetime = true,
            RequireExpirationTime = true,
            RequireSignedTokens = true,
            ClockSkew = TimeSpan.Zero,
            ValidAlgorithms = [SecurityAlgorithms.HmacSha256]
        }).ConfigureAwait(false);

        if (!result.IsValid || result.Claims is null) return null;
        if (!result.Claims.TryGetValue("sub", out var subject) || subject is not string accountId ||
            string.IsNullOrWhiteSpace(accountId))
            return null;
        if (!result.Claims.TryGetValue("purpose", out var purpose) || purpose is not "mfa")
            return null;

        return new ChallengeValidation(accountId);
    }

    public (string Token, string Hash) CreateRefreshToken()
    {
        var raw = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32))
            .TrimEnd('=').Replace('+', '-').Replace('/', '_');
        return (raw, HashRefreshToken(raw));
    }

    public string HashRefreshToken(string rawToken) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(rawToken)));
}

public sealed record ChallengeValidation(string AccountId);
