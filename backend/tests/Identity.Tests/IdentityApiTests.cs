using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using Identity.Infrastructure.Persistence;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;

namespace Identity.Tests;

/// <summary>
/// End-to-end HTTP contract for the production identity slice against the real
/// host and a real PostgreSQL container. No mocked persistence, no in-memory
/// provider, no test authentication scheme.
/// </summary>
public sealed class IdentityApiTests : IClassFixture<IdentityTestHost>
{
    private readonly IdentityTestHost _host;
    private readonly HttpClient _client;

    public IdentityApiTests(IdentityTestHost host)
    {
        _host = host;
        _client = host.Client;
    }

    private sealed record TokenBody(
        string AccessToken,
        string TokenType,
        DateTime ExpiresAt,
        string RefreshToken,
        DateTime RefreshTokenExpiresAt,
        string AccountId,
        string Role,
        bool DriverApproved,
        bool Approved,
        bool MfaRequired,
        string? ChallengeToken);

    private sealed record SessionBody(
        string AccountId, string Role, bool DriverApproved, string? DisplayName,
        string? Phone, bool Approved, bool Disabled, DateTime? ExpiresAt, bool MfaEnabled);
    private sealed record CreatedBody(
        string AccountId, string Role, bool Approved, bool Disabled, string? DisplayName,
        string? Phone, DateTime CreatedAt);
    private sealed record EnrollBody(string AccountId, string Secret, string OtpauthUrl);
    private sealed record ErrorBody(string Code, string Message);

    private static string NewAccountId(string prefix) => $"{prefix}-{Guid.NewGuid():N}";

    private static async Task<HttpResponseMessage> PostJsonAsync(
        HttpClient client, string path, object? body = null, string? bearer = null,
        bool admin = false, string? adminKey = null)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, path);
        if (body is not null) request.Content = JsonContent.Create(body);
        if (bearer is not null)
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", bearer);
        if (admin)
            request.Headers.Add(IdentityProductionOptions.AdminHeaderName,
                adminKey ?? IdentityTestHost.AdminKey);
        return await client.SendAsync(request);
    }

    private static async Task<HttpResponseMessage> GetAsync(
        HttpClient client, string path, string bearer)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", bearer);
        return await client.SendAsync(request);
    }

    private static async Task<HttpResponseMessage> CreateAccountAsync(
        HttpClient client, string accountId, string password = "correct-horse-battery",
        string role = "Rider")
    {
        return await PostJsonAsync(client, "/auth/accounts", new
        {
            accountIdentifier = accountId,
            password,
            role
        }, admin: true);
    }

    private static async Task<HttpResponseMessage> RegisterAsync(
        HttpClient client, string accountId, string password = "correct-horse-battery",
        string role = "Rider", string? displayName = null)
    {
        return await PostJsonAsync(client, "/auth/register", new
        {
            accountIdentifier = accountId,
            password,
            role,
            displayName
        });
    }

    private static async Task<TokenBody> LoginAsync(HttpClient client, string accountId,
        string password = "correct-horse-battery")
    {
        var response = await PostJsonAsync(client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password
        });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(body);
        return body;
    }

    [Fact]
    public async Task Login_ThenSession_ReturnsAccountRoleAndExpiry()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);

        var tokens = await LoginAsync(_client, accountId);
        Assert.Equal(accountId, tokens.AccountId);
        Assert.Equal("Rider", tokens.Role);
        Assert.True(tokens.DriverApproved);
        Assert.Equal("Bearer", tokens.TokenType);
        Assert.False(string.IsNullOrWhiteSpace(tokens.AccessToken));
        Assert.False(string.IsNullOrWhiteSpace(tokens.RefreshToken));
        Assert.True(tokens.ExpiresAt > DateTime.UtcNow);
        Assert.True(tokens.RefreshTokenExpiresAt > tokens.ExpiresAt);

        var sessionResponse = await GetAsync(_client, "/auth/session", tokens.AccessToken);
        Assert.Equal(HttpStatusCode.OK, sessionResponse.StatusCode);
        var session = await sessionResponse.Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(session);
        Assert.Equal(accountId, session.AccountId);
        Assert.Equal("Rider", session.Role);
        Assert.True(session.DriverApproved);
        Assert.False(session.Disabled);
        Assert.NotNull(session.ExpiresAt);
        Assert.True(session.ExpiresAt > DateTime.UtcNow);
        Assert.False(session.MfaEnabled);
    }

    [Fact]
    public async Task Login_UnknownAccountAndWrongPassword_ReturnSameGeneric401()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);

        var wrongPassword = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "definitely-wrong-password"
        });
        var unknownAccount = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = NewAccountId("missing"),
            password = "definitely-wrong-password"
        });

        Assert.Equal(HttpStatusCode.Unauthorized, wrongPassword.StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, unknownAccount.StatusCode);
        var first = await wrongPassword.Content.ReadFromJsonAsync<ErrorBody>();
        var second = await unknownAccount.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("INVALID_CREDENTIALS", first?.Code);
        Assert.Equal(first?.Code, second?.Code);
        Assert.Equal(first?.Message, second?.Message);
    }

    [Fact]
    public async Task DisabledAccount_LoginReturns423_AndExistingSessionIsRevoked()
    {
        var accountId = NewAccountId("driver");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId, role: "Driver")).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var disable = await PostJsonAsync(_client, $"/auth/accounts/{accountId}/disable", admin: true);
        Assert.Equal(HttpStatusCode.OK, disable.StatusCode);

        var login = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "correct-horse-battery"
        });
        Assert.Equal((HttpStatusCode)423, login.StatusCode);
        var error = await login.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("ACCOUNT_DISABLED", error?.Code);

        Assert.Equal(HttpStatusCode.Unauthorized,
            (await GetAsync(_client, "/auth/session", tokens.AccessToken)).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized,
            (await PostJsonAsync(_client, "/auth/refresh",
                new { refreshToken = tokens.RefreshToken })).StatusCode);
    }

    [Fact]
    public async Task Refresh_RotatesToken_AndRejectsReuse()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);
        var original = await LoginAsync(_client, accountId);

        var firstRefresh = await PostJsonAsync(_client, "/auth/refresh",
            new { refreshToken = original.RefreshToken });
        Assert.Equal(HttpStatusCode.OK, firstRefresh.StatusCode);
        var rotated = await firstRefresh.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(rotated);
        Assert.NotEqual(original.RefreshToken, rotated.RefreshToken);
        Assert.NotEqual(original.AccessToken, rotated.AccessToken);

        var reuse = await PostJsonAsync(_client, "/auth/refresh",
            new { refreshToken = original.RefreshToken });
        Assert.Equal(HttpStatusCode.Unauthorized, reuse.StatusCode);
        var reuseError = await reuse.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("INVALID_REFRESH_TOKEN", reuseError?.Code);

        var secondRefresh = await PostJsonAsync(_client, "/auth/refresh",
            new { refreshToken = rotated.RefreshToken });
        Assert.Equal(HttpStatusCode.OK, secondRefresh.StatusCode);
    }

    [Fact]
    public async Task Logout_RevokesAccessSessionAndRefreshToken()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var logout = await PostJsonAsync(_client, "/auth/logout", bearer: tokens.AccessToken);
        Assert.Equal(HttpStatusCode.NoContent, logout.StatusCode);

        Assert.Equal(HttpStatusCode.Unauthorized,
            (await GetAsync(_client, "/auth/session", tokens.AccessToken)).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized,
            (await PostJsonAsync(_client, "/auth/refresh",
                new { refreshToken = tokens.RefreshToken })).StatusCode);
    }

    [Fact]
    public async Task AdminAccountCreation_RequiresKey_AndRejectsDuplicate()
    {
        var accountId = NewAccountId("admin-created");

        Assert.Equal(HttpStatusCode.Unauthorized,
            (await PostJsonAsync(_client, "/auth/accounts", new
            {
                accountIdentifier = accountId,
                password = "correct-horse-battery",
                role = "Rider"
            })).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized,
            (await PostJsonAsync(_client, "/auth/accounts", new
            {
                accountIdentifier = accountId,
                password = "correct-horse-battery",
                role = "Rider"
            }, admin: true, adminKey: "wrong-admin-key")).StatusCode);

        var created = await CreateAccountAsync(_client, accountId);
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var body = await created.Content.ReadFromJsonAsync<CreatedBody>();
        Assert.NotNull(body);
        Assert.Equal(accountId, body.AccountId);
        Assert.False(body.Disabled);
        Assert.True(body.Approved);

        var duplicate = await CreateAccountAsync(_client, accountId);
        Assert.Equal(HttpStatusCode.Conflict, duplicate.StatusCode);
    }

    [Fact]
    public async Task Mfa_EnrollActivate_LoginChallenge_Verify_Succeeds()
    {
        var accountId = NewAccountId("mfa");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);

        var enroll = await PostJsonAsync(_client, $"/auth/accounts/{accountId}/mfa/enroll", admin: true);
        Assert.Equal(HttpStatusCode.OK, enroll.StatusCode);
        var enrolled = await enroll.Content.ReadFromJsonAsync<EnrollBody>();
        Assert.NotNull(enrolled);
        Assert.False(string.IsNullOrWhiteSpace(enrolled.Secret));
        Assert.Contains("otpauth://totp/", enrolled.OtpauthUrl);

        var activationCode = Totp.ComputeCode(enrolled.Secret, DateTimeOffset.UtcNow);
        var activate = await PostJsonAsync(_client, $"/auth/accounts/{accountId}/mfa/activate",
            new { code = activationCode }, admin: true);
        Assert.Equal(HttpStatusCode.OK, activate.StatusCode);

        var challengeResponse = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "correct-horse-battery"
        });
        Assert.Equal(HttpStatusCode.OK, challengeResponse.StatusCode);
        var challenge = await challengeResponse.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(challenge);
        Assert.True(challenge.MfaRequired);
        Assert.False(string.IsNullOrWhiteSpace(challenge.ChallengeToken));
        Assert.True(string.IsNullOrWhiteSpace(challenge.AccessToken));

        var verify = await PostJsonAsync(_client, "/auth/mfa/verify", new
        {
            challengeToken = challenge.ChallengeToken,
            code = Totp.ComputeCode(enrolled.Secret, DateTimeOffset.UtcNow)
        });
        Assert.Equal(HttpStatusCode.OK, verify.StatusCode);
        var tokens = await verify.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(tokens);
        Assert.Equal(accountId, tokens.AccountId);
        Assert.False(string.IsNullOrWhiteSpace(tokens.AccessToken));

        var session = await GetAsync(_client, "/auth/session", tokens.AccessToken);
        Assert.Equal(HttpStatusCode.OK, session.StatusCode);
        var sessionBody = await session.Content.ReadFromJsonAsync<SessionBody>();
        Assert.True(sessionBody?.MfaEnabled);
    }

    [Fact]
    public async Task Mfa_Verify_WrongCode_Returns401()
    {
        var accountId = NewAccountId("mfa-wrong");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);

        var enroll = await PostJsonAsync(_client, $"/auth/accounts/{accountId}/mfa/enroll", admin: true);
        var enrolled = await enroll.Content.ReadFromJsonAsync<EnrollBody>();
        Assert.NotNull(enrolled);
        var code = Totp.ComputeCode(enrolled.Secret, DateTimeOffset.UtcNow);
        Assert.Equal(HttpStatusCode.OK,
            (await PostJsonAsync(_client, $"/auth/accounts/{accountId}/mfa/activate",
                new { code }, admin: true)).StatusCode);

        var challengeResponse = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "correct-horse-battery"
        });
        var challenge = await challengeResponse.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(challenge);

        var wrongCode = code[0] == '0' ? "1" + code[1..] : "0" + code[1..];
        var verify = await PostJsonAsync(_client, "/auth/mfa/verify", new
        {
            challengeToken = challenge.ChallengeToken,
            code = wrongCode
        });
        Assert.Equal(HttpStatusCode.Unauthorized, verify.StatusCode);
        var error = await verify.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("INVALID_MFA_CODE", error?.Code);
    }

    [Fact]
    public async Task Register_Rider_IsApprovedImmediately_AndCanLogin()
    {
        var accountId = NewAccountId("new-rider") + "@example.test";
        var created = await RegisterAsync(_client, accountId, displayName: "  Ngọc Anh  ");
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var body = await created.Content.ReadFromJsonAsync<CreatedBody>();
        Assert.NotNull(body);
        Assert.Equal("Rider", body.Role);
        Assert.True(body.Approved);
        Assert.False(body.Disabled);
        Assert.Equal("Ngọc Anh", body.DisplayName);

        var tokens = await LoginAsync(_client, accountId);
        Assert.Equal("Rider", tokens.Role);
        Assert.True(tokens.DriverApproved);

        var session = await (await GetAsync(_client, "/auth/session", tokens.AccessToken))
            .Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(session);
        Assert.True(session.Approved);
        Assert.Equal("Ngọc Anh", session.DisplayName);
    }

    [Fact]
    public async Task Register_PhoneIdentifier_StoresE164Phone()
    {
        var phone = $"+8490{Random.Shared.Next(1_000_000, 9_999_999)}";
        var created = await RegisterAsync(_client, phone);
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var body = await created.Content.ReadFromJsonAsync<CreatedBody>();
        Assert.NotNull(body);
        Assert.Equal(phone, body.AccountId);
        Assert.Equal(phone, body.Phone);
        Assert.True(body.Approved);

        var tokens = await LoginAsync(_client, phone);
        var session = await (await GetAsync(_client, "/auth/session", tokens.AccessToken))
            .Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(session);
        Assert.Equal(phone, session.Phone);
    }

    [Fact]
    public async Task Register_DuplicateAccount_Returns409()
    {
        var accountId = NewAccountId("duplicate") + "@example.test";
        Assert.Equal(HttpStatusCode.Created, (await RegisterAsync(_client, accountId)).StatusCode);

        var duplicate = await RegisterAsync(_client, accountId);
        Assert.Equal(HttpStatusCode.Conflict, duplicate.StatusCode);
        var error = await duplicate.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("ACCOUNT_EXISTS", error?.Code);
    }

    [Fact]
    public async Task Register_InvalidIdentifierPasswordOrRole_Returns400()
    {
        var invalidIdentifier = await RegisterAsync(_client, "not-an-email-or-phone", "correct-horse-battery");
        Assert.Equal(HttpStatusCode.BadRequest, invalidIdentifier.StatusCode);

        var shortPassword = await RegisterAsync(
            _client, NewAccountId("short") + "@example.test", "short");
        Assert.Equal(HttpStatusCode.BadRequest, shortPassword.StatusCode);

        var badRole = await RegisterAsync(
            _client, NewAccountId("role") + "@example.test", role: "Admin");
        Assert.Equal(HttpStatusCode.BadRequest, badRole.StatusCode);
    }

    [Fact]
    public async Task Register_Driver_StartsPending_LoginAllowed_UntilAdminApproves()
    {
        var accountId = NewAccountId("new-driver") + "@example.test";
        var created = await RegisterAsync(_client, accountId, role: "Driver");
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var createdBody = await created.Content.ReadFromJsonAsync<CreatedBody>();
        Assert.NotNull(createdBody);
        Assert.Equal("Driver", createdBody.Role);
        Assert.False(createdBody.Approved);

        // Login is allowed so the client can show the waiting-for-approval
        // state; the token/claim makes the driver unapproved.
        var pendingTokens = await LoginAsync(_client, accountId);
        Assert.Equal("Driver", pendingTokens.Role);
        Assert.False(pendingTokens.DriverApproved);
        Assert.False(pendingTokens.Approved);

        var pendingSession = await (await GetAsync(_client, "/auth/session",
            pendingTokens.AccessToken)).Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(pendingSession);
        Assert.False(pendingSession.DriverApproved);

        var approve = await PostJsonAsync(_client,
            $"/auth/accounts/{Uri.EscapeDataString(accountId)}/approve", admin: true);
        Assert.Equal(HttpStatusCode.OK, approve.StatusCode);

        // Session reads live approval state; a fresh login carries it in the token.
        var approvedSession = await (await GetAsync(_client, "/auth/session",
            pendingTokens.AccessToken)).Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(approvedSession);
        Assert.True(approvedSession.DriverApproved);

        var approvedTokens = await LoginAsync(_client, accountId);
        Assert.True(approvedTokens.DriverApproved);

        var approveWithoutAdmin = await PostJsonAsync(_client,
            $"/auth/accounts/{Uri.EscapeDataString(accountId)}/approve");
        Assert.Equal(HttpStatusCode.Unauthorized, approveWithoutAdmin.StatusCode);
    }

    [Fact]
    public async Task Login_FiveFailures_LocksAccountWithGeneric429()
    {
        var accountId = NewAccountId("lockout");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);

        for (var attempt = 0; attempt < 5; attempt++)
        {
            var wrong = await PostJsonAsync(_client, "/auth/login", new
            {
                accountIdentifier = accountId,
                password = "definitely-wrong-password"
            });
            Assert.Equal(HttpStatusCode.Unauthorized, wrong.StatusCode);
            var error = await wrong.Content.ReadFromJsonAsync<ErrorBody>();
            Assert.Equal("INVALID_CREDENTIALS", error?.Code);
        }

        var locked = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "correct-horse-battery"
        });
        Assert.Equal((HttpStatusCode)429, locked.StatusCode);
        var lockedError = await locked.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("TOO_MANY_ATTEMPTS", lockedError?.Code);
    }

    [Fact]
    public async Task Admin_CanEnableDisabledAccount()
    {
        var accountId = NewAccountId("enable");
        Assert.Equal(HttpStatusCode.Created, (await CreateAccountAsync(_client, accountId)).StatusCode);
        Assert.Equal(HttpStatusCode.OK,
            (await PostJsonAsync(_client, $"/auth/accounts/{accountId}/disable", admin: true)).StatusCode);

        var disabledLogin = await PostJsonAsync(_client, "/auth/login", new
        {
            accountIdentifier = accountId,
            password = "correct-horse-battery"
        });
        Assert.Equal((HttpStatusCode)423, disabledLogin.StatusCode);

        var enable = await PostJsonAsync(_client, $"/auth/accounts/{accountId}/enable", admin: true);
        Assert.Equal(HttpStatusCode.OK, enable.StatusCode);
        var body = await enable.Content.ReadFromJsonAsync<CreatedBody>();
        Assert.NotNull(body);
        Assert.False(body.Disabled);

        var enabledTokens = await LoginAsync(_client, accountId);
        Assert.Equal(accountId, enabledTokens.AccountId);
    }

    [Fact]
    public async Task ProductionEndpoints_AreNotMapped_WhenFlagIsDisabled()
    {
        await using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("Identity:Production:Enabled", "false");
        });
        var client = factory.CreateClient();

        var response = await PostJsonAsync(client, "/auth/login", new
        {
            accountIdentifier = "nobody",
            password = "nothing-to-see-here"
        });
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }

    [Fact]
    public async Task Migration_Applied_AndSchemaMatchesModel()
    {
        await using var scope = _host.Factory.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<IdentityDbContext>();

        var applied = await db.Database.GetAppliedMigrationsAsync();
        Assert.Contains("20261126090000_InitialIdentity", applied);
        Assert.Contains("20261127120000_AccountApprovalAndProfile", applied);

        var connection = db.Database.GetDbConnection();
        await connection.OpenAsync();

        await using var columns = connection.CreateCommand();
        columns.CommandText = """
            select count(*) from information_schema.columns
            where table_schema = 'public' and table_name = 'identity_accounts'
            """;
        Assert.Equal(13L, (long)(await columns.ExecuteScalarAsync())!);

        await using var tokenColumns = connection.CreateCommand();
        tokenColumns.CommandText = """
            select count(*) from information_schema.columns
            where table_schema = 'public' and table_name = 'identity_refresh_tokens'
            """;
        Assert.Equal(6L, (long)(await tokenColumns.ExecuteScalarAsync())!);

        await using var index = connection.CreateCommand();
        index.CommandText = """
            select count(*) from pg_indexes
            where schemaname = 'public'
              and indexname = 'ux_identity_refresh_tokens_token_hash'
            """;
        Assert.Equal(1L, (long)(await index.ExecuteScalarAsync())!);
    }
}

public sealed class TotpTests
{
    // RFC 6238 Appendix B SHA-1 vector: secret "12345678901234567890",
    // T = 59s, 8 digits -> 94287082, therefore the 6-digit code is 287082.
    [Fact]
    public void Rfc6238Sha1Vector_ProducesExpectedSixDigitCode()
    {
        const string secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        var code = Totp.ComputeCode(secret, DateTimeOffset.FromUnixTimeSeconds(59));
        Assert.Equal("287082", code);
        Assert.True(Totp.Verify(secret, "287082", DateTimeOffset.FromUnixTimeSeconds(59)));
        Assert.False(Totp.Verify(secret, "000000", DateTimeOffset.FromUnixTimeSeconds(59)));
    }
}
