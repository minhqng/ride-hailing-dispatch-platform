using System.Globalization;
using System.Security.Cryptography;
using System.Security.Claims;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Identity.Infrastructure.Persistence;
using Microsoft.AspNetCore.RateLimiting;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Security;

namespace Identity;

/// <summary>
/// Production identity slice endpoints. Mapped only when
/// Identity:Production:Enabled is true; the Development demo remains under
/// /auth/demo and is untouched.
/// </summary>
public static class IdentityEndpoints
{
    private const int MaxPasswordLength = 1024;
    private const int MinPasswordLength = 8;
    private const int MaxIdentifierLength = 128;
    private const int MaxDisplayNameLength = 100;
    private const int MaxPhoneLength = 32;

    private static readonly Regex EmailPattern = new(
        @"^[^@\s]+@[^@\s]+\.[^@\s]+$",
        RegexOptions.Compiled | RegexOptions.CultureInvariant);

    // E.164: leading +, first digit non-zero, 8-15 total digits.
    private static readonly Regex PhonePattern = new(
        @"^\+[1-9]\d{7,14}$",
        RegexOptions.Compiled | RegexOptions.CultureInvariant);

    public sealed record LoginRequest(string? AccountIdentifier, string? Password);
    public sealed record RegisterRequest(
        string? AccountIdentifier, string? Password, string? Role, string? DisplayName);
    public sealed record CreateAccountRequest(
        string? AccountIdentifier, string? Password, string? Role, string? DisplayName = null);
    public sealed record RefreshRequest(string? RefreshToken);
    public sealed record MfaVerifyRequest(string? ChallengeToken, string? Code);
    public sealed record MfaActivateRequest(string? Code);

    public static void MapProductionIdentityEndpoints(
        this WebApplication app, IdentityProductionOptions options)
    {
        var auth = app.MapGroup("/auth");

        auth.MapPost("/login", async (
            LoginRequest? request, HttpContext http, IdentityDbContext db,
            IdentityPasswordHasher hasher, IdentityTokenService tokens,
            LoginAttemptLimiter limiter, CancellationToken cancellationToken) =>
        {
            if (request is null || string.IsNullOrWhiteSpace(request.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return InvalidRequest("accountIdentifier and password are required.");

            var identifier = NormalizeIdentifier(request.AccountIdentifier);
            var rawIdentifier = request.AccountIdentifier.Trim();
            var clientKey = ClientKey(http);
            var now = DateTime.UtcNow;

            // Reject oversized input before hashing; keep the response generic.
            if (request.Password.Length > MaxPasswordLength)
            {
                limiter.RecordFailure(identifier, clientKey, now);
                return InvalidCredentials();
            }

            // Generic lockout response: it does not disclose whether the
            // identifier exists, only that this account+IP budget is spent.
            if (limiter.IsLocked(identifier, clientKey, now))
                return TooManyLoginAttempts();

            // Legacy admin-created identifiers were stored with their original
            // casing; prefer the normalized match and fall back without
            // creating a second account for the same mailbox.
            var account = await db.Accounts.AsNoTracking()
                .Where(x => x.AccountId == identifier || x.AccountId == rawIdentifier)
                .OrderBy(x => x.AccountId == identifier ? 0 : 1)
                .FirstOrDefaultAsync(cancellationToken);

            if (account is null)
            {
                hasher.VerifyDummy(request.Password);
                limiter.RecordFailure(identifier, clientKey, now);
                return InvalidCredentials();
            }

            if (!hasher.Verify(request.Password, account.PasswordHash,
                    account.PasswordSalt, account.Iterations))
            {
                limiter.RecordFailure(identifier, clientKey, now);
                return InvalidCredentials();
            }

            limiter.Reset(identifier, clientKey);
            if (account.Disabled) return AccountDisabled();

            if (account.MfaEnabled)
            {
                var challenge = tokens.CreateChallengeToken(account.AccountId, now);
                return Results.Ok(new
                {
                    mfaRequired = true,
                    challengeToken = challenge.Token,
                    expiresAt = challenge.ExpiresAt,
                    role = account.Role,
                    driverApproved = account.Approved
                });
            }

            var (pair, row) = BuildTokenPair(tokens, account, now);
            db.RefreshTokens.Add(row);
            await db.SaveChangesAsync(cancellationToken);
            return Results.Ok(TokenPayload(pair));
        });

        auth.MapPost("/mfa/verify", async (
            MfaVerifyRequest? request, IdentityDbContext db,
            IdentityTokenService tokens, MfaSecretProtector protector,
            CancellationToken cancellationToken) =>
        {
            if (request is null || string.IsNullOrWhiteSpace(request.ChallengeToken) ||
                string.IsNullOrWhiteSpace(request.Code))
                return InvalidRequest("challengeToken and code are required.");

            var challenge = await tokens.ValidateChallengeTokenAsync(
                request.ChallengeToken, cancellationToken);
            if (challenge is null) return InvalidMfaChallenge();

            var account = await db.Accounts.AsNoTracking()
                .SingleOrDefaultAsync(x => x.AccountId == challenge.AccountId, cancellationToken);
            if (account is null || account.Disabled) return InvalidMfaChallenge();
            if (!account.MfaEnabled ||
                !protector.TryUnprotect(account.AccountId, account.MfaSecretEncrypted, out var secret))
                return InvalidMfaChallenge();

            if (!Totp.Verify(secret, request.Code.Trim(), DateTimeOffset.UtcNow))
                return Results.Json(new
                {
                    code = "INVALID_MFA_CODE",
                    message = "The verification code is invalid."
                }, statusCode: StatusCodes.Status401Unauthorized);

            var now = DateTime.UtcNow;
            var (pair, row) = BuildTokenPair(tokens, account, now);
            db.RefreshTokens.Add(row);
            await db.SaveChangesAsync(cancellationToken);
            return Results.Ok(TokenPayload(pair));
        });

        auth.MapPost("/refresh", async (
            RefreshRequest? request, IdentityDbContext db, IdentityTokenService tokens,
            CancellationToken cancellationToken) =>
        {
            if (request is null || string.IsNullOrWhiteSpace(request.RefreshToken))
                return InvalidRefreshToken();

            var presentedHash = tokens.HashRefreshToken(request.RefreshToken);
            var now = DateTime.UtcNow;

            await using var transaction = await db.Database.BeginTransactionAsync(cancellationToken);
            var existing = await db.RefreshTokens.AsNoTracking()
                .Include(x => x.Account)
                .SingleOrDefaultAsync(x => x.TokenHash == presentedHash, cancellationToken);
            if (existing?.Account is null || existing.RevokedAt is not null ||
                existing.ExpiresAt <= now || existing.Account.Disabled)
            {
                await transaction.RollbackAsync(cancellationToken);
                return InvalidRefreshToken();
            }

            // Conditional update makes rotation single-use under concurrency:
            // only one request can observe RevokedAt IS NULL.
            var revoked = await db.RefreshTokens
                .Where(x => x.Id == existing.Id && x.RevokedAt == null && x.ExpiresAt > now)
                .ExecuteUpdateAsync(setters => setters
                    .SetProperty(x => x.RevokedAt, now), cancellationToken);
            if (revoked != 1)
            {
                await transaction.RollbackAsync(cancellationToken);
                return InvalidRefreshToken();
            }

            var (pair, row) = BuildTokenPair(tokens, existing.Account, now);
            db.RefreshTokens.Add(row);
            await db.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return Results.Ok(TokenPayload(pair));
        });

        auth.MapPost("/logout", async (
            ClaimsPrincipal user, IdentityDbContext db, CancellationToken cancellationToken) =>
        {
            var subject = RuntimeAuthentication.Subject(user);
            if (subject is null) return Unauthenticated();

            if (Guid.TryParse(user.FindFirstValue("sid"), out var refreshTokenId))
            {
                var now = DateTime.UtcNow;
                await db.RefreshTokens
                    .Where(x => x.Id == refreshTokenId && x.AccountId == subject &&
                                x.RevokedAt == null)
                    .ExecuteUpdateAsync(setters => setters
                        .SetProperty(x => x.RevokedAt, now), cancellationToken);
            }

            // Logout is idempotent: a valid token with no live session still
            // reports success.
            return Results.NoContent();
        }).RequireAuthorization();

        auth.MapGet("/session", async (
            ClaimsPrincipal user, IdentityDbContext db, CancellationToken cancellationToken) =>
        {
            var subject = RuntimeAuthentication.Subject(user);
            if (subject is null) return Unauthenticated();

            var account = await db.Accounts.AsNoTracking()
                .SingleOrDefaultAsync(x => x.AccountId == subject, cancellationToken);
            if (account is null || account.Disabled) return Unauthenticated();

            if (Guid.TryParse(user.FindFirstValue("sid"), out var refreshTokenId))
            {
                var now = DateTime.UtcNow;
                var sessionAlive = await db.RefreshTokens.AsNoTracking()
                    .AnyAsync(x => x.Id == refreshTokenId && x.AccountId == subject &&
                                   x.RevokedAt == null && x.ExpiresAt > now, cancellationToken);
                if (!sessionAlive) return Unauthenticated();
            }

            return Results.Ok(new
            {
                accountId = account.AccountId,
                role = account.Role,
                driverApproved = account.Approved,
                displayName = account.DisplayName,
                phone = account.Phone,
                approved = account.Approved,
                disabled = account.Disabled,
                expiresAt = ExpiresAt(user),
                mfaEnabled = account.MfaEnabled
            });
        }).RequireAuthorization();

        // P1-2 profile edit (docs/09 P1-2): the authenticated account may change
        // its own display name and contact phone only. The body is parsed by
        // hand so an absent property never means "clear", and so any property
        // outside the editable set is rejected instead of silently ignored —
        // that is the mass-assignment guard for role/approval/disabled.
        auth.MapMethods("/me", ["PATCH"], async (
            HttpRequest http, ClaimsPrincipal user, IdentityDbContext db,
            CancellationToken cancellationToken) =>
        {
            var subject = RuntimeAuthentication.Subject(user);
            if (subject is null) return Unauthenticated();

            // Reading an untrusted body can fail two ways: malformed JSON
            // (JsonException) and invalid UTF-8, which System.Text.Json only
            // materialises when the string is read (InvalidOperationException
            // wrapping DecoderFallbackException). Both are the same typed 400
            // here; neither may reach the client as a 500.
            ProfilePatch patch;
            try
            {
                patch = await ReadProfilePatchAsync(http.Body, cancellationToken);
            }
            catch (Exception ex) when (ex is JsonException or InvalidOperationException
                or ArgumentException or DecoderFallbackException)
            {
                return InvalidRequest("The request body must be valid JSON.");
            }

            if (patch.Error is { } bodyError) return InvalidRequest(bodyError);

            if (!patch.HasDisplayName && !patch.HasPhone)
                return InvalidRequest("Supply at least one of displayName or phone.");

            var normalizedName = patch.HasDisplayName ? TrimToNull(patch.DisplayName) : null;
            if (normalizedName is { Length: > MaxDisplayNameLength })
                return InvalidRequest(
                    $"displayName must be at most {MaxDisplayNameLength} characters.");

            var normalizedPhone = patch.HasPhone ? TrimToNull(patch.Phone) : null;
            if (patch.HasPhone && normalizedPhone is not null &&
                (normalizedPhone.Length > MaxPhoneLength ||
                 !PhonePattern.IsMatch(normalizedPhone)))
                return InvalidRequest(
                    "phone must be an E.164 number such as +84912345678.");

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == subject, cancellationToken);
            // A token for a missing or disabled account must not mutate
            // anything: the same fail-closed answer as GET /auth/session.
            if (account is null || account.Disabled) return Unauthenticated();

            if (patch.HasPhone && normalizedPhone is not null &&
                await db.Accounts.AnyAsync(
                    x => x.Phone == normalizedPhone && x.AccountId != subject,
                    cancellationToken))
            {
                return PhoneInUse();
            }

            if (patch.HasDisplayName) account.DisplayName = normalizedName;
            if (patch.HasPhone) account.Phone = normalizedPhone;
            account.UpdatedAt = DateTime.UtcNow;

            try
            {
                await db.SaveChangesAsync(cancellationToken);
            }
            catch (DbUpdateException ex)
                when (ex.InnerException is PostgresException
                    { SqlState: PostgresErrorCodes.UniqueViolation })
            {
                // Two concurrent requests can both pass the pre-check; the
                // partial unique index is what actually decides.
                return PhoneInUse();
            }

            return Results.Ok(AccountPayload(account));
        }).RequireAuthorization();

        auth.MapPost("/register", async (
            RegisterRequest? request, IdentityDbContext db, IdentityPasswordHasher hasher,
            IdentityProductionOptions production, CancellationToken cancellationToken) =>
        {
            if (request is null || string.IsNullOrWhiteSpace(request.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return InvalidRequest("accountIdentifier and password are required.");

            var accountId = NormalizeIdentifier(request.AccountIdentifier);
            if (accountId.Length > MaxIdentifierLength || !IsValidIdentifier(accountId))
                return InvalidRequest(
                    "accountIdentifier must be a valid email address or E.164 phone number.");
            if (request.Password.Length is < MinPasswordLength or > MaxPasswordLength)
                return InvalidRequest(
                    $"password must be between {MinPasswordLength} and {MaxPasswordLength} characters.");
            if (request.Role is not ("Rider" or "Driver"))
                return InvalidRequest("role must be Rider or Driver.");

            var displayName = string.IsNullOrWhiteSpace(request.DisplayName)
                ? null
                : request.DisplayName.Trim();
            if (displayName is { Length: > MaxDisplayNameLength })
                return InvalidRequest(
                    $"displayName must be at most {MaxDisplayNameLength} characters.");

            if (await db.Accounts.AnyAsync(
                    x => x.AccountId == accountId || x.AccountId == request.AccountIdentifier.Trim(),
                    cancellationToken))
                return AccountExists();

            var now = DateTime.UtcNow;
            var hash = hasher.Hash(request.Password, production.PasswordIterations);
            var account = new IdentityAccount
            {
                AccountId = accountId,
                Role = request.Role,
                PasswordHash = hash.Hash,
                PasswordSalt = hash.Salt,
                Iterations = hash.Iterations,
                Disabled = false,
                // Riders are usable immediately. A Driver authenticates but
                // stays pending until an operator approves the account.
                Approved = request.Role == "Rider",
                DisplayName = displayName,
                Phone = PhonePattern.IsMatch(accountId) ? accountId : null,
                MfaEnabled = false,
                CreatedAt = now,
                UpdatedAt = now
            };

            db.Accounts.Add(account);
            try
            {
                await db.SaveChangesAsync(cancellationToken);
            }
            catch (DbUpdateException ex)
                when (ex.InnerException is PostgresException { SqlState: PostgresErrorCodes.UniqueViolation })
            {
                return AccountExists();
            }

            return Results.Created(
                $"/auth/accounts/{Uri.EscapeDataString(accountId)}", AccountPayload(account));
        }).RequireRateLimiting("auth-register");

        auth.MapPost("/accounts", async (
            HttpRequest http, CreateAccountRequest? request, IdentityDbContext db,
            IdentityPasswordHasher hasher, IdentityProductionOptions production,
            CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();
            if (request is null || string.IsNullOrWhiteSpace(request.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return InvalidRequest("accountIdentifier, password and role are required.");

            var accountId = NormalizeIdentifier(request.AccountIdentifier);
            if (accountId.Length > MaxIdentifierLength)
                return InvalidRequest("accountIdentifier must be at most 128 characters.");
            if (request.Password.Length is < MinPasswordLength or > MaxPasswordLength)
                return InvalidRequest(
                    $"password must be between {MinPasswordLength} and {MaxPasswordLength} characters.");
            if (request.Role is not ("Rider" or "Driver"))
                return InvalidRequest("role must be Rider or Driver.");
            var displayName = string.IsNullOrWhiteSpace(request.DisplayName)
                ? null
                : request.DisplayName.Trim();
            if (displayName is { Length: > MaxDisplayNameLength })
                return InvalidRequest(
                    $"displayName must be at most {MaxDisplayNameLength} characters.");

            if (await db.Accounts.AnyAsync(
                    x => x.AccountId == accountId || x.AccountId == request.AccountIdentifier.Trim(),
                    cancellationToken))
                return AccountExists();

            var now = DateTime.UtcNow;
            var hash = hasher.Hash(request.Password, production.PasswordIterations);
            var account = new IdentityAccount
            {
                AccountId = accountId,
                Role = request.Role,
                PasswordHash = hash.Hash,
                PasswordSalt = hash.Salt,
                Iterations = hash.Iterations,
                // Admin-created accounts are trusted and start approved.
                Disabled = false,
                Approved = true,
                DisplayName = displayName,
                Phone = PhonePattern.IsMatch(accountId) ? accountId : null,
                MfaEnabled = false,
                CreatedAt = now,
                UpdatedAt = now
            };

            db.Accounts.Add(account);
            try
            {
                await db.SaveChangesAsync(cancellationToken);
            }
            catch (DbUpdateException ex)
                when (ex.InnerException is PostgresException { SqlState: PostgresErrorCodes.UniqueViolation })
            {
                return AccountExists();
            }

            return Results.Created($"/auth/accounts/{Uri.EscapeDataString(accountId)}",
                AccountPayload(account));
        });

        auth.MapPost("/accounts/{id}/approve", async (
            string id, HttpRequest http, IdentityDbContext db,
            IdentityProductionOptions production, CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == id, cancellationToken);
            if (account is null) return AccountNotFound();

            if (!account.Approved)
            {
                account.Approved = true;
                account.UpdatedAt = DateTime.UtcNow;
                await db.SaveChangesAsync(cancellationToken);
            }

            return Results.Ok(AccountPayload(account));
        });

        auth.MapPost("/accounts/{id}/enable", async (
            string id, HttpRequest http, IdentityDbContext db,
            IdentityProductionOptions production, CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == id, cancellationToken);
            if (account is null) return AccountNotFound();

            if (account.Disabled)
            {
                account.Disabled = false;
                account.UpdatedAt = DateTime.UtcNow;
                await db.SaveChangesAsync(cancellationToken);
            }

            return Results.Ok(AccountPayload(account));
        });

        auth.MapPost("/accounts/{id}/disable", async (
            string id, HttpRequest http, IdentityDbContext db,
            IdentityProductionOptions production, CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == id, cancellationToken);
            if (account is null) return AccountNotFound();

            var now = DateTime.UtcNow;
            await using var transaction = await db.Database.BeginTransactionAsync(cancellationToken);
            account.Disabled = true;
            account.UpdatedAt = now;
            await db.RefreshTokens
                .Where(x => x.AccountId == id && x.RevokedAt == null)
                .ExecuteUpdateAsync(setters => setters
                    .SetProperty(x => x.RevokedAt, now), cancellationToken);
            await db.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);

            return Results.Ok(AccountPayload(account));
        });

        auth.MapPost("/accounts/{id}/mfa/enroll", async (
            string id, HttpRequest http, IdentityDbContext db, MfaSecretProtector protector,
            IdentityProductionOptions production, CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == id, cancellationToken);
            if (account is null) return AccountNotFound();
            if (account.Disabled) return AccountDisabled();
            if (account.MfaEnabled)
                return Results.Json(new
                {
                    code = "MFA_ALREADY_ENABLED",
                    message = "MFA is already enabled; disable/re-enroll is not supported by this slice."
                }, statusCode: StatusCodes.Status409Conflict);

            var secret = Totp.GenerateSecret();
            account.MfaSecretEncrypted = protector.Protect(account.AccountId, secret);
            account.MfaEnabled = false;
            account.UpdatedAt = DateTime.UtcNow;
            await db.SaveChangesAsync(cancellationToken);

            return Results.Ok(new
            {
                accountId = account.AccountId,
                secret,
                otpauthUrl = Totp.BuildOtpAuthUri(production.MfaIssuer, account.AccountId, secret),
                algorithm = "SHA1",
                digits = Totp.Digits,
                period = Totp.PeriodSeconds
            });
        });

        auth.MapPost("/accounts/{id}/mfa/activate", async (
            string id, HttpRequest http, MfaActivateRequest? request, IdentityDbContext db,
            MfaSecretProtector protector, IdentityProductionOptions production,
            CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();
            if (request is null || string.IsNullOrWhiteSpace(request.Code))
                return InvalidRequest("code is required.");

            var account = await db.Accounts
                .SingleOrDefaultAsync(x => x.AccountId == id, cancellationToken);
            if (account is null) return AccountNotFound();
            if (account.Disabled) return AccountDisabled();
            if (account.MfaEnabled)
                return Results.Json(new
                {
                    code = "MFA_ALREADY_ENABLED",
                    message = "MFA is already enabled."
                }, statusCode: StatusCodes.Status409Conflict);
            if (!protector.TryUnprotect(account.AccountId, account.MfaSecretEncrypted, out var secret))
                return Results.Json(new
                {
                    code = "MFA_NOT_ENROLLED",
                    message = "Enroll MFA before activating it."
                }, statusCode: StatusCodes.Status409Conflict);

            if (!Totp.Verify(secret, request.Code.Trim(), DateTimeOffset.UtcNow))
                return Results.Json(new
                {
                    code = "INVALID_MFA_CODE",
                    message = "The verification code is invalid."
                }, statusCode: StatusCodes.Status401Unauthorized);

            account.MfaEnabled = true;
            account.UpdatedAt = DateTime.UtcNow;
            await db.SaveChangesAsync(cancellationToken);
            return Results.Ok(new { accountId = account.AccountId, mfaEnabled = true });
        });
    }

    private static (IssuedTokenPair Pair, RefreshToken Row) BuildTokenPair(
        IdentityTokenService tokens, IdentityAccount account, DateTime now)
    {
        var refreshTokenId = Guid.NewGuid();
        var (accessToken, accessExpiresAt) = tokens.CreateAccessToken(
            account.AccountId, account.Role, account.Approved, refreshTokenId, now);
        var (refreshToken, refreshHash) = tokens.CreateRefreshToken();
        var refreshExpiresAt = now.Add(tokens.RefreshTokenLifetime);

        var pair = new IssuedTokenPair(accessToken, accessExpiresAt, refreshToken,
            refreshExpiresAt, refreshTokenId, account.AccountId, account.Role, account.Approved);
        var row = new RefreshToken
        {
            Id = refreshTokenId,
            AccountId = account.AccountId,
            TokenHash = refreshHash,
            ExpiresAt = refreshExpiresAt,
            CreatedAt = now
        };
        return (pair, row);
    }

    private static object TokenPayload(IssuedTokenPair pair) => new
    {
        accessToken = pair.AccessToken,
        tokenType = "Bearer",
        expiresAt = pair.AccessExpiresAt,
        refreshToken = pair.RefreshToken,
        refreshTokenExpiresAt = pair.RefreshTokenExpiresAt,
        accountId = pair.AccountId,
        role = pair.Role,
        driverApproved = pair.DriverApproved,
        approved = pair.DriverApproved
    };

    private static object AccountPayload(IdentityAccount account) => new
    {
        accountId = account.AccountId,
        role = account.Role,
        approved = account.Approved,
        driverApproved = account.Approved,
        disabled = account.Disabled,
        displayName = account.DisplayName,
        phone = account.Phone,
        createdAt = account.CreatedAt
    };

    /// <summary>One validated-by-shape profile PATCH body.</summary>
    private readonly record struct ProfilePatch(
        bool HasDisplayName,
        string? DisplayName,
        bool HasPhone,
        string? Phone,
        string? Error);

    /// <summary>
    /// Reads only the two editable properties. Every other property is reported
    /// as an error instead of being ignored, which is what stops a client from
    /// mass-assigning role, approval or identity.
    /// </summary>
    private static async Task<ProfilePatch> ReadProfilePatchAsync(
        Stream body, CancellationToken cancellationToken)
    {
        using var document = await JsonDocument.ParseAsync(body, cancellationToken: cancellationToken);
        var root = document.RootElement;
        if (root.ValueKind != JsonValueKind.Object)
            return new ProfilePatch(false, null, false, null,
                "The request body must be a JSON object.");

        var hasDisplayName = false;
        var hasPhone = false;
        string? displayName = null;
        string? phone = null;

        foreach (var property in root.EnumerateObject())
        {
            switch (property.Name)
            {
                case "displayName":
                    if (property.Value.ValueKind is not (JsonValueKind.String or JsonValueKind.Null))
                        return new ProfilePatch(false, null, false, null,
                            "displayName must be a string or null.");
                    hasDisplayName = true;
                    displayName = property.Value.ValueKind == JsonValueKind.Null
                        ? null
                        : property.Value.GetString();
                    break;
                case "phone":
                    if (property.Value.ValueKind is not (JsonValueKind.String or JsonValueKind.Null))
                        return new ProfilePatch(false, null, false, null,
                            "phone must be a string or null.");
                    hasPhone = true;
                    phone = property.Value.ValueKind == JsonValueKind.Null
                        ? null
                        : property.Value.GetString();
                    break;
                default:
                    return new ProfilePatch(false, null, false, null,
                        $"'{property.Name}' is not an editable profile field.");
            }
        }

        return new ProfilePatch(hasDisplayName, displayName, hasPhone, phone, null);
    }

    /// <summary>Trimmed value, or null when the supplied value is blank.</summary>
    private static string? TrimToNull(string? value)
    {
        var trimmed = value?.Trim();
        return string.IsNullOrEmpty(trimmed) ? null : trimmed;
    }

    private static string NormalizeIdentifier(string identifier)
    {
        var trimmed = identifier.Trim();
        return trimmed.Contains('@') ? trimmed.ToLowerInvariant() : trimmed;
    }

    private static bool IsValidIdentifier(string identifier) =>
        EmailPattern.IsMatch(identifier) || PhonePattern.IsMatch(identifier);

    private static string ClientKey(HttpContext http) =>
        http.Connection.RemoteIpAddress?.ToString() ?? "unknown";

    private static bool IsAdmin(HttpRequest request, IdentityProductionOptions options)
    {
        if (!request.Headers.TryGetValue(IdentityProductionOptions.AdminHeaderName, out var values) ||
            values.Count != 1 || string.IsNullOrEmpty(values[0]))
            return false;

        var supplied = SHA256.HashData(Encoding.UTF8.GetBytes(values[0]!));
        var expected = SHA256.HashData(Encoding.UTF8.GetBytes(options.AdminKey));
        return CryptographicOperations.FixedTimeEquals(supplied, expected);
    }

    private static DateTime? ExpiresAt(ClaimsPrincipal user) =>
        long.TryParse(user.FindFirstValue("exp"), NumberStyles.None,
            CultureInfo.InvariantCulture, out var seconds)
            ? DateTimeOffset.FromUnixTimeSeconds(seconds).UtcDateTime
            : null;

    private static IResult InvalidRequest(string message) =>
        Results.BadRequest(new { code = "INVALID_REQUEST", message });

    private static IResult InvalidCredentials() =>
        Results.Json(new
        {
            code = "INVALID_CREDENTIALS",
            message = "The account identifier or password is invalid."
        }, statusCode: StatusCodes.Status401Unauthorized);

    private static IResult PhoneInUse() =>
        Results.Json(new
        {
            code = "PHONE_ALREADY_IN_USE",
            message = "The phone number already belongs to another account."
        }, statusCode: StatusCodes.Status409Conflict);

    private static IResult AccountExists() =>
        Results.Json(new
        {
            code = "ACCOUNT_EXISTS",
            message = "The account already exists."
        }, statusCode: StatusCodes.Status409Conflict);

    private static IResult TooManyLoginAttempts() =>
        Results.Json(new
        {
            code = "TOO_MANY_ATTEMPTS",
            message = "Too many sign-in attempts. Try again later."
        }, statusCode: StatusCodes.Status429TooManyRequests);

    private static IResult InvalidRefreshToken() =>
        Results.Json(new
        {
            code = "INVALID_REFRESH_TOKEN",
            message = "The refresh token is invalid, expired or revoked."
        }, statusCode: StatusCodes.Status401Unauthorized);

    private static IResult InvalidMfaChallenge() =>
        Results.Json(new
        {
            code = "INVALID_MFA_CHALLENGE",
            message = "The MFA challenge is invalid or expired."
        }, statusCode: StatusCodes.Status401Unauthorized);

    private static IResult AccountDisabled() =>
        Results.Json(new
        {
            code = "ACCOUNT_DISABLED",
            message = "The account is disabled."
        }, statusCode: StatusCodes.Status423Locked);

    private static IResult AccountNotFound() =>
        Results.Json(new
        {
            code = "ACCOUNT_NOT_FOUND",
            message = "The account does not exist."
        }, statusCode: StatusCodes.Status404NotFound);

    private static IResult AdminUnauthorized() =>
        Results.Json(new
        {
            code = "UNAUTHORIZED_ADMIN",
            message = "A valid X-Identity-Admin-Key header is required."
        }, statusCode: StatusCodes.Status401Unauthorized);

    private static IResult Unauthenticated() =>
        Results.Json(new
        {
            code = "UNAUTHENTICATED",
            message = "The session is missing, expired or revoked."
        }, statusCode: StatusCodes.Status401Unauthorized);
}
