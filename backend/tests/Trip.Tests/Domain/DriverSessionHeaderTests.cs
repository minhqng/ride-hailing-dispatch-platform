using System.Security.Claims;
using Microsoft.AspNetCore.Http;
using RideHailing.Security;

namespace Trip.Tests.Domain;

// Mobile Identity tokens do not carry Driver session claims yet. The signed
// grant presented in dedicated headers is accepted only when it equals the
// server-owned assignment; claims remain authoritative when present.
public sealed class DriverSessionHeaderTests
{
    private static DefaultHttpContext Context(long epoch, string? session)
    {
        var context = new DefaultHttpContext();
        if (epoch >= 0) context.Request.Headers[RuntimeAuthentication.DriverSessionEpochHeader] = epoch.ToString();
        if (session is not null) context.Request.Headers[RuntimeAuthentication.DriverSessionIdHeader] = session;
        return context;
    }

    private static ClaimsPrincipal Driver(params Claim[] extra)
    {
        var claims = new List<Claim> { new("sub", "driver-1"), new("role", "Driver") };
        claims.AddRange(extra);
        return new ClaimsPrincipal(new ClaimsIdentity(claims, "test"));
    }

    [Fact]
    public void Header_grant_matches_when_the_token_has_no_session_claims()
    {
        var context = Context(4, "98f48e36-a986-4926-86a3-f1bb90b6e83c");
        Assert.True(RuntimeAuthentication.SessionMatches(context, 4, "98f48e36-a986-4926-86a3-f1bb90b6e83c"));
    }

    [Fact]
    public void Missing_or_stale_header_grant_fails_closed()
    {
        Assert.False(RuntimeAuthentication.SessionMatches(Context(4, null), 4, "session-a"));
        Assert.False(RuntimeAuthentication.SessionMatches(Context(3, "session-a"), 4, "session-a"));
        Assert.False(RuntimeAuthentication.SessionMatches(Context(4, "session-b"), 4, "session-a"));
    }

    [Fact]
    public void Claims_remain_authoritative_over_headers()
    {
        var context = Context(9, "header-session");
        var user = Driver(
            new Claim("driver_session_epoch", "4"),
            new Claim("driver_session_id", "claim-session"));
        context.User = user;

        Assert.True(RuntimeAuthentication.SessionMatches(context, 4, "claim-session"));
        Assert.False(RuntimeAuthentication.SessionMatches(context, 9, "header-session"));
    }

    [Fact]
    public void TryDriverSession_resolves_claims_then_headers()
    {
        var claimContext = Context(9, "header-session");
        claimContext.User = Driver(
            new Claim("driver_session_epoch", "4"),
            new Claim("driver_session_id", "claim-session"));
        Assert.True(RuntimeAuthentication.TryDriverSession(claimContext.User, claimContext, out var epoch, out var session));
        Assert.Equal(4, epoch);
        Assert.Equal("claim-session", session);

        var headerContext = Context(4, "header-session");
        headerContext.User = Driver();
        Assert.True(RuntimeAuthentication.TryDriverSession(headerContext.User, headerContext, out epoch, out session));
        Assert.Equal(4, epoch);
        Assert.Equal("header-session", session);

        Assert.False(RuntimeAuthentication.TryDriverSession(Driver(), Context(-1, null), out _, out _));
    }
}
