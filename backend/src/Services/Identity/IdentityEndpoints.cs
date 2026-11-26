using System.Globalization;
using System.Security.Cryptography;
using System.Security.Claims;
using System.Text;
using Identity.Infrastructure.Persistence;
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

    public sealed record LoginRequest(string? AccountIdentifier, string? Password);
    public sealed record CreateAccountRequest(string? AccountIdentifier, string? Password, string? Role);
    public sealed record RefreshRequest(string? RefreshToken);
    public sealed record MfaVerifyRequest(string? ChallengeToken, string? Code);
    public sealed record MfaActivateRequest(string? Code);

    public static void MapProductionIdentityEndpoints(
        this WebApplication app, IdentityProductionOptions options)
    {
        var auth = app.MapGroup("/auth");

        auth.MapPost("/login", async (
            LoginRequest? request, IdentityDbContext db, IdentityPasswordHasher hasher,
            IdentityTokenService tokens, CancellationToken cancellationToken) =>
        {
            if (request is null || string.IsNullOrWhiteSpace(request.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return InvalidRequest("accountIdentifier and password are required.");

            var identifier = request.AccountIdentifier.Trim();
            var account = await db.Accounts.AsNoTracking()
                .SingleOrDefaultAsync(x => x.AccountId == identifier, cancellationToken);

            if (account is null)
            {
                hasher.VerifyDummy(request.Password);
                return InvalidCredentials();
            }

            if (!hasher.Verify(request.Password, account.PasswordHash,
                    account.PasswordSalt, account.Iterations))
                return InvalidCredentials();

            if (account.Disabled) return AccountDisabled();

            var now = DateTime.UtcNow;
            if (account.MfaEnabled)
            {
                var challenge = tokens.CreateChallengeToken(account.AccountId, now);
                return Results.Ok(new
                {
                    mfaRequired = true,
                    challengeToken = challenge.Token,
                    expiresAt = challenge.ExpiresAt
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
                expiresAt = ExpiresAt(user),
                mfaEnabled = account.MfaEnabled
            });
        }).RequireAuthorization();

        auth.MapPost("/accounts", async (
            HttpRequest http, CreateAccountRequest? request, IdentityDbContext db,
            IdentityPasswordHasher hasher, IdentityProductionOptions production,
            CancellationToken cancellationToken) =>
        {
            if (!IsAdmin(http, production)) return AdminUnauthorized();
            if (request is null || string.IsNullOrWhiteSpace(request.AccountIdentifier) ||
                string.IsNullOrEmpty(request.Password))
                return InvalidRequest("accountIdentifier, password and role are required.");

            var accountId = request.AccountIdentifier.Trim();
            if (accountId.Length > 128)
                return InvalidRequest("accountIdentifier must be at most 128 characters.");
            if (request.Password.Length is < MinPasswordLength or > MaxPasswordLength)
                return InvalidRequest(
                    $"password must be between {MinPasswordLength} and {MaxPasswordLength} characters.");
            if (request.Role is not ("Rider" or "Driver"))
                return InvalidRequest("role must be Rider or Driver.");

            if (await db.Accounts.AnyAsync(x => x.AccountId == accountId, cancellationToken))
                return Results.Json(new
                {
                    code = "ACCOUNT_EXISTS",
                    message = "The account already exists."
                }, statusCode: StatusCodes.Status409Conflict);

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
                return Results.Json(new
                {
                    code = "ACCOUNT_EXISTS",
                    message = "The account already exists."
                }, statusCode: StatusCodes.Status409Conflict);
            }

            return Results.Created($"/auth/accounts/{Uri.EscapeDataString(accountId)}", new
            {
                accountId = account.AccountId,
                role = account.Role,
                disabled = account.Disabled,
                createdAt = account.CreatedAt
            });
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

            return Results.Ok(new { accountId = account.AccountId, disabled = true });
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
            account.AccountId, account.Role, refreshTokenId, now);
        var (refreshToken, refreshHash) = tokens.CreateRefreshToken();
        var refreshExpiresAt = now.Add(tokens.RefreshTokenLifetime);

        var pair = new IssuedTokenPair(accessToken, accessExpiresAt, refreshToken,
            refreshExpiresAt, refreshTokenId, account.AccountId, account.Role);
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
        role = pair.Role
    };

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
