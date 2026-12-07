using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using Identity.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;

namespace Identity.Tests;

/// <summary>
/// P1-2 profile edit contract (docs/09 P1-2: `PATCH /auth/me`, validate
/// phone/email, session claim; edit name/phone; duplicate phone rejected; role
/// and approval unchanged; an existing session keeps working).
///
/// Every case runs against the real Identity host and a real PostgreSQL
/// container, so uniqueness, persistence and session survival are proven by the
/// same schema the service deploys.
/// </summary>
public sealed class IdentityProfileTests : IClassFixture<IdentityTestHost>
{
    private readonly IdentityTestHost _host;
    private readonly HttpClient _client;

    public IdentityProfileTests(IdentityTestHost host)
    {
        _host = host;
        _client = host.Client;
    }

    private sealed record TokenBody(
        string AccessToken, string RefreshToken, string AccountId, string Role,
        bool DriverApproved, bool Approved);

    private sealed record ProfileBody(
        string AccountId, string Role, bool Approved, bool DriverApproved, bool Disabled,
        string? DisplayName, string? Phone);

    private sealed record SessionBody(
        string AccountId, string Role, bool DriverApproved, bool Approved, bool Disabled,
        string? DisplayName, string? Phone, DateTime? ExpiresAt, bool MfaEnabled);

    private sealed record ErrorBody(string Code, string Message);

    private const string Password = "correct-horse-battery";

    private static string NewAccountId(string prefix) => $"{prefix}-{Guid.NewGuid():N}";

    private static string NewPhone() =>
        "+849" + Guid.NewGuid().ToString("N")[..8].Replace('a', '1').Replace('b', '2')
            .Replace('c', '3').Replace('d', '4').Replace('e', '5').Replace('f', '6');

    private static async Task<HttpResponseMessage> SendAsync(
        HttpClient client, HttpMethod method, string path, object? body = null,
        string? bearer = null, bool admin = false)
    {
        using var request = new HttpRequestMessage(method, path);
        if (body is not null) request.Content = JsonContent.Create(body);
        if (bearer is not null)
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", bearer);
        if (admin)
            request.Headers.Add(IdentityProductionOptions.AdminHeaderName, IdentityTestHost.AdminKey);
        return await client.SendAsync(request);
    }

    private static Task<HttpResponseMessage> CreateAccountAsync(
        HttpClient client, string accountId, string role = "Rider") =>
        SendAsync(client, HttpMethod.Post, "/auth/accounts", new
        {
            accountIdentifier = accountId,
            password = Password,
            role
        }, admin: true);

    private static async Task<TokenBody> LoginAsync(
        HttpClient client, string accountId, string password = Password)
    {
        var response = await SendAsync(client, HttpMethod.Post, "/auth/login", new
        {
            accountIdentifier = accountId,
            password
        });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(body);
        return body;
    }

    private static async Task<ProfileBody> PatchProfileAsync(
        HttpClient client, string bearer, object body)
    {
        var response = await SendAsync(client, HttpMethod.Patch, "/auth/me", body, bearer);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var profile = await response.Content.ReadFromJsonAsync<ProfileBody>();
        Assert.NotNull(profile);
        return profile;
    }

    private static async Task<SessionBody> ReadSessionAsync(HttpClient client, string bearer)
    {
        var response = await SendAsync(client, HttpMethod.Get, "/auth/session", bearer: bearer);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var session = await response.Content.ReadFromJsonAsync<SessionBody>();
        Assert.NotNull(session);
        return session;
    }

    [Fact]
    public async Task Rider_UpdatesOwnNameAndPhone_AndProfileReadReturnsPersistedValues()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var phone = NewPhone();
        var updated = await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Nguyễn An",
            phone
        });

        Assert.Equal(accountId, updated.AccountId);
        Assert.Equal("Rider", updated.Role);
        Assert.Equal("Nguyễn An", updated.DisplayName);
        Assert.Equal(phone, updated.Phone);

        // The authoritative read must agree with the write, from a fresh call.
        var session = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.Equal("Nguyễn An", session.DisplayName);
        Assert.Equal(phone, session.Phone);
    }

    [Fact]
    public async Task Driver_UpdatesOwnNameAndPhone_AndKeepsStableIdentity()
    {
        var accountId = NewAccountId("driver");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId, role: "Driver")).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var phone = NewPhone();
        var updated = await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Trần Bình",
            phone
        });

        // The login identity is not a mutable contact value: AccountId and Role
        // are untouched even though the phone changed.
        Assert.Equal(accountId, updated.AccountId);
        Assert.Equal("Driver", updated.Role);
        Assert.True(updated.Approved);
        Assert.Equal("Trần Bình", updated.DisplayName);
        Assert.Equal(phone, updated.Phone);

        // Sign-in still uses the original identifier.
        var relogin = await LoginAsync(_client, accountId);
        Assert.Equal(accountId, relogin.AccountId);
        Assert.Equal("Driver", relogin.Role);
    }

    [Fact]
    public async Task ProfileUpdate_RejectsInvalidValues()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var cases = new object[]
        {
            new { phone = "0912345678" },                 // not E.164
            new { phone = "+84 912 345 678" },            // spaces
            new { phone = "+0123456789" },                // leading zero
            new { displayName = new string('a', 101) },   // over the limit
            new { displayName = 42 },                     // wrong JSON type
            new { role = "Driver" },                      // privileged field
            new { approved = true },                      // privileged field
            new { disabled = false },                     // privileged field
            new { accountId = "someone-else" },           // stable identity
            new { }                                       // nothing to change
        };

        foreach (var body in cases)
        {
            var response = await SendAsync(
                _client, HttpMethod.Patch, "/auth/me", body, tokens.AccessToken);
            Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
            var error = await response.Content.ReadFromJsonAsync<ErrorBody>();
            Assert.Equal("INVALID_REQUEST", error?.Code);
        }

        // Nothing was persisted by any rejected request.
        var session = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.Null(session.Phone);
        Assert.Null(session.DisplayName);
    }

    [Fact]
    public async Task ProfileUpdate_PreExistingIdentifierPhone_IsRetainedUntilChanged()
    {
        // Registration seeds `phone` from a phone-shaped identifier, so the very
        // first account already occupies that number. Updating only the name must
        // not disturb it, and a second account cannot take it.
        var phone = NewPhone();
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, phone)).StatusCode);
        var owner = await LoginAsync(_client, phone);

        var updated = await PatchProfileAsync(_client, owner.AccessToken, new
        {
            displayName = "Chủ số"
        });
        Assert.Equal(phone, updated.Phone);
        Assert.Equal(phone, updated.AccountId);

        var rival = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, rival)).StatusCode);
        var rivalTokens = await LoginAsync(_client, rival);
        var conflict = await SendAsync(
            _client, HttpMethod.Patch, "/auth/me", new { phone }, rivalTokens.AccessToken);
        Assert.Equal(HttpStatusCode.Conflict, conflict.StatusCode);
        var error = await conflict.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("PHONE_ALREADY_IN_USE", error?.Code);
    }

    [Fact]
    public async Task ProfileUpdate_DuplicatePhone_IsRejectedAndLeavesBothAccountsIntact()
    {
        var first = NewAccountId("rider");
        var second = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, first)).StatusCode);
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, second)).StatusCode);
        var firstTokens = await LoginAsync(_client, first);
        var secondTokens = await LoginAsync(_client, second);

        var phone = NewPhone();
        await PatchProfileAsync(_client, firstTokens.AccessToken, new { phone });

        var duplicate = await SendAsync(
            _client, HttpMethod.Patch, "/auth/me", new { phone }, secondTokens.AccessToken);
        Assert.Equal(HttpStatusCode.Conflict, duplicate.StatusCode);

        var owner = await ReadSessionAsync(_client, firstTokens.AccessToken);
        var rival = await ReadSessionAsync(_client, secondTokens.AccessToken);
        Assert.Equal(phone, owner.Phone);
        Assert.Null(rival.Phone);
    }

    [Fact]
    public async Task ProfileUpdate_ConcurrentDuplicateUpdates_CannotViolateUniqueness()
    {
        const int contenders = 4;
        var accounts = new List<string>();
        var tokens = new List<string>();
        for (var index = 0; index < contenders; index++)
        {
            var accountId = NewAccountId($"race{index}");
            Assert.Equal(HttpStatusCode.Created,
                (await CreateAccountAsync(_client, accountId)).StatusCode);
            accounts.Add(accountId);
            tokens.Add((await LoginAsync(_client, accountId)).AccessToken);
        }

        var contested = NewPhone();
        var responses = await Task.WhenAll(tokens.Select(bearer =>
            SendAsync(_client, HttpMethod.Patch, "/auth/me", new { phone = contested }, bearer)));

        Assert.Equal(1, responses.Count(response => response.StatusCode == HttpStatusCode.OK));
        Assert.All(
            responses.Where(response => response.StatusCode != HttpStatusCode.OK),
            response => Assert.Equal(HttpStatusCode.Conflict, response.StatusCode));

        // Exactly one account owns the number; the rest keep none.
        var sessions = await Task.WhenAll(tokens.Select(bearer => ReadSessionAsync(_client, bearer)));
        Assert.Single(sessions, session => session.Phone == contested);
    }

    [Fact]
    public async Task ProfileUpdate_CannotBeAppliedToAnotherAccount()
    {
        var target = NewAccountId("victim");
        var attacker = NewAccountId("attacker");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, target)).StatusCode);
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, attacker)).StatusCode);
        var targetTokens = await LoginAsync(_client, target);
        var attackerTokens = await LoginAsync(_client, attacker);

        // There is no account selector in the contract: the path is always
        // literally /auth/me, so an attempt to address another account is a
        // non-editable field and is refused wholesale.
        var attempt = await SendAsync(_client, HttpMethod.Patch, "/auth/me", new
        {
            accountId = target,
            displayName = "Chiếm tài khoản"
        }, attackerTokens.AccessToken);
        Assert.Equal(HttpStatusCode.BadRequest, attempt.StatusCode);

        var unchanged = await ReadSessionAsync(_client, targetTokens.AccessToken);
        Assert.Null(unchanged.DisplayName);
        var own = await ReadSessionAsync(_client, attackerTokens.AccessToken);
        Assert.Null(own.DisplayName);
    }

    [Fact]
    public async Task ProfileUpdate_WithoutBearer_FailsClosed()
    {
        var anonymous = await SendAsync(
            _client, HttpMethod.Patch, "/auth/me", new { displayName = "Nặc danh" });
        Assert.Equal(HttpStatusCode.Unauthorized, anonymous.StatusCode);

        var garbage = await SendAsync(
            _client, HttpMethod.Patch, "/auth/me", new { displayName = "Nặc danh" },
            "not-a-real-token");
        Assert.Equal(HttpStatusCode.Unauthorized, garbage.StatusCode);
    }

    [Fact]
    public async Task ProfileUpdate_DoesNotTouchRoleApprovalOrDisabledState()
    {
        // A pending Driver authenticates but is unapproved. Profile edit must not
        // flip approval, and it must work while the account is still pending.
        // /auth/register accepts only email or E.164 identifiers, so the
        // pending Driver uses a mailbox while a separate phone is set later.
        var accountId = $"pending-{Guid.NewGuid():N}@toi.local";
        var register = await SendAsync(_client, HttpMethod.Post, "/auth/register", new
        {
            accountIdentifier = accountId,
            password = Password,
            role = "Driver",
            displayName = "Tài xế chờ duyệt"
        });
        Assert.Equal(HttpStatusCode.Created, register.StatusCode);

        var tokens = await LoginAsync(_client, accountId);
        Assert.False(tokens.DriverApproved);

        var updated = await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Tài xế chờ duyệt 2"
        });
        Assert.False(updated.Approved);
        Assert.False(updated.DriverApproved);
        Assert.Equal("Driver", updated.Role);

        var funds = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.False(funds.Approved);
        Assert.False(funds.Disabled);

        using var scope = _host.Factory.Services.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<IdentityDbContext>();
        var stored = await db.Accounts.AsNoTracking()
            .SingleAsync(account => account.AccountId == accountId);
        Assert.Equal("Tài xế chờ duyệt 2", stored.DisplayName);
        Assert.False(stored.Approved);
        Assert.False(stored.Disabled);
        Assert.Equal("Driver", stored.Role);
    }

    [Fact]
    public async Task ProfileUpdate_KeepsExistingSessionAndRefreshUsable()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Phiên ổn định",
            phone = NewPhone()
        });

        // The access token issued before the change still authenticates.
        var session = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.Equal("Phiên ổn định", session.DisplayName);

        // Refresh still rotates and the new token still reads the new profile.
        var refresh = await SendAsync(_client, HttpMethod.Post, "/auth/refresh", new
        {
            refreshToken = tokens.RefreshToken
        });
        Assert.Equal(HttpStatusCode.OK, refresh.StatusCode);
        var rotated = await refresh.Content.ReadFromJsonAsync<TokenBody>();
        Assert.NotNull(rotated);
        Assert.False(string.IsNullOrWhiteSpace(rotated.AccessToken));
        Assert.NotEqual(tokens.RefreshToken, rotated.RefreshToken);

        var afterRefresh = await ReadSessionAsync(_client, rotated.AccessToken);
        Assert.Equal("Phiên ổn định", afterRefresh.DisplayName);

        // Logout still revokes the rotated session.
        var logout = await SendAsync(
            _client, HttpMethod.Post, "/auth/logout", bearer: rotated.AccessToken);
        Assert.Equal(HttpStatusCode.NoContent, logout.StatusCode);
        var revoked = await SendAsync(
            _client, HttpMethod.Get, "/auth/session", bearer: rotated.AccessToken);
        Assert.Equal(HttpStatusCode.Unauthorized, revoked.StatusCode);
    }

    [Fact]
    public async Task ProfileUpdate_OfDisabledAccount_FailsClosed()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        var disable = await SendAsync(
            _client, HttpMethod.Post, $"/auth/accounts/{Uri.EscapeDataString(accountId)}/disable",
            admin: true);
        Assert.Equal(HttpStatusCode.OK, disable.StatusCode);

        var attempt = await SendAsync(
            _client, HttpMethod.Patch, "/auth/me", new { displayName = "Sau khi khoá" },
            tokens.AccessToken);
        Assert.Equal(HttpStatusCode.Unauthorized, attempt.StatusCode);

        using var scope = _host.Factory.Services.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<IdentityDbContext>();
        var stored = await db.Accounts.AsNoTracking()
            .SingleAsync(account => account.AccountId == accountId);
        Assert.Null(stored.DisplayName);
    }

    [Fact]
    public async Task ProfileUpdate_CanClearOptionalFields()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Tạm thời",
            phone = NewPhone()
        });

        var cleared = await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = (string?)null,
            phone = (string?)null
        });
        Assert.Null(cleared.DisplayName);
        Assert.Null(cleared.Phone);

        // An empty string is the same request as null, not a stored blank.
        await PatchProfileAsync(_client, tokens.AccessToken, new
        {
            displayName = "Có tên",
            phone = ""
        });
        var session = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.Equal("Có tên", session.DisplayName);
        Assert.Null(session.Phone);
    }

    [Fact]
    public async Task ProfileUpdate_MalformedBodyAndInvalidUtf8_ReturnTyped400()
    {
        var accountId = NewAccountId("rider");
        Assert.Equal(HttpStatusCode.Created,
            (await CreateAccountAsync(_client, accountId)).StatusCode);
        var tokens = await LoginAsync(_client, accountId);

        // Invalid UTF-8 used to escape as an unhandled transcoder exception and
        // a 500; an untrusted body must always end in the typed 400.
        var invalidUtf8 = new byte[]
        {
            (byte)'{', (byte)'"', (byte)'d', (byte)'i', (byte)'s', (byte)'p', (byte)'l',
            (byte)'a', (byte)'y', (byte)'N', (byte)'a', (byte)'m', (byte)'e', (byte)'"',
            (byte)':', (byte)'"', 0xFF, 0xFE, (byte)'"', (byte)'}'
        };
        using var request = new HttpRequestMessage(HttpMethod.Patch, "/auth/me")
        {
            Content = new ByteArrayContent(invalidUtf8)
        };
        request.Content.Headers.ContentType =
            new MediaTypeHeaderValue("application/json") { CharSet = "utf-8" };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", tokens.AccessToken);

        using var response = await _client.SendAsync(request);
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var error = await response.Content.ReadFromJsonAsync<ErrorBody>();
        Assert.Equal("INVALID_REQUEST", error?.Code);

        // Truncated JSON and an empty body take the same path.
        foreach (var body in new[] { "{\"displayName\":", "" })
        {
            using var malformed = new HttpRequestMessage(HttpMethod.Patch, "/auth/me")
            {
                Content = new StringContent(body, System.Text.Encoding.UTF8, "application/json")
            };
            malformed.Headers.Authorization =
                new AuthenticationHeaderValue("Bearer", tokens.AccessToken);
            using var malformedResponse = await _client.SendAsync(malformed);
            Assert.Equal(HttpStatusCode.BadRequest, malformedResponse.StatusCode);
        }

        var session = await ReadSessionAsync(_client, tokens.AccessToken);
        Assert.Null(session.DisplayName);
    }
}
