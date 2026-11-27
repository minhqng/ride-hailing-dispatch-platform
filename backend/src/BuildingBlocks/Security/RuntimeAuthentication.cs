using System.Globalization;
using System.Security.Claims;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

namespace RideHailing.Security;

public static class RuntimeAuthentication
{
    // Missing credentials never create an identity. Existing test hosts can register
    // their own scheme; deployed hosts must provision all three validator settings.
    public static IServiceCollection AddConfiguredRideBearer(this IServiceCollection services, IConfiguration config)
    {
        var issuer = config["Authentication:Issuer"];
        var audience = config["Authentication:Audience"];
        var key = config["Authentication:SigningKey"];
        if (new[] { issuer, audience, key }.Any(x => !string.IsNullOrWhiteSpace(x)))
            services.AddRideBearer(issuer!, audience!, key!);
        else services.AddAuthentication();
        return services;
    }

    public static AuthorizationPolicy ServicePolicy(IConfiguration config, string role)
    {
        var subject = config[$"ServiceIdentity:{role}Subject"];
        return new AuthorizationPolicyBuilder().RequireAuthenticatedUser().RequireRole(role)
            .RequireAssertion(c => !string.IsNullOrWhiteSpace(subject) && Subject(c.User) == subject).Build();
    }

    public static string? Subject(ClaimsPrincipal user)
    {
        if (user.Identity?.IsAuthenticated != true) return null;
        var ids = user.FindAll("sub").Concat(user.FindAll(ClaimTypes.NameIdentifier))
            .Select(x => x.Value).Distinct(StringComparer.Ordinal).ToArray();
        return ids.Length == 1 && !string.IsNullOrWhiteSpace(ids[0]) && ids[0].Length <= 128 ? ids[0] : null;
    }

    /// <summary>
    /// True only when the authenticated principal carries exactly the service
    /// role and the configured service subject. Used for read-only endpoints
    /// that two service identities may call; never a bypass of either policy.
    /// </summary>
    public static bool IsService(ClaimsPrincipal user, IConfiguration config, string role)
    {
        var subject = config[$"ServiceIdentity:{role}Subject"];
        return !string.IsNullOrWhiteSpace(subject) && user.IsInRole(role) && Subject(user) == subject;
    }

    public const string DriverSessionEpochHeader = "X-Driver-Session-Epoch";
    public const string DriverSessionIdHeader = "X-Driver-Session-Id";

    public static bool SessionMatches(ClaimsPrincipal user, long epoch, string? sessionId) =>
        long.TryParse(user.FindFirstValue("driver_session_epoch"), NumberStyles.None,
            CultureInfo.InvariantCulture, out var suppliedEpoch) && suppliedEpoch == epoch &&
        !string.IsNullOrWhiteSpace(sessionId) && user.FindFirstValue("driver_session_id") == sessionId;

    /// <summary>
    /// Session match for mobile requests. Production Identity tokens do not yet
    /// carry Driver session claims, so an authenticated Driver may present the
    /// current server-issued grant in dedicated headers instead. The values are
    /// still compared to the server-owned assignment; absent or stale values
    /// fail closed exactly like missing claims.
    /// </summary>
    public static bool SessionMatches(HttpContext http, long epoch, string? sessionId)
    {
        if (TryClaimSession(http.User, out var claimEpoch, out var claimSession))
            return claimEpoch == epoch && claimSession == sessionId;
        return HeaderSessionMatches(http, epoch, sessionId);
    }

    /// <summary>
    /// Resolves the presented Driver grant from claims first, then headers.
    /// Returns false when neither source carries a complete grant.
    /// </summary>
    public static bool TryDriverSession(ClaimsPrincipal user, HttpContext? http,
        out long epoch, out string? sessionId)
    {
        if (TryClaimSession(user, out epoch, out sessionId)) return true;
        if (http is not null &&
            long.TryParse(http.Request.Headers[DriverSessionEpochHeader].FirstOrDefault(),
                NumberStyles.None, CultureInfo.InvariantCulture, out epoch) &&
            http.Request.Headers[DriverSessionIdHeader].FirstOrDefault() is { Length: > 0 } fromHeader)
        {
            sessionId = fromHeader;
            return true;
        }
        epoch = 0;
        sessionId = null;
        return false;
    }

    private static bool TryClaimSession(ClaimsPrincipal user, out long epoch, out string? sessionId)
    {
        if (long.TryParse(user.FindFirstValue("driver_session_epoch"), NumberStyles.None,
                CultureInfo.InvariantCulture, out epoch) &&
            user.FindFirstValue("driver_session_id") is { Length: > 0 } fromClaim)
        {
            sessionId = fromClaim;
            return true;
        }
        epoch = 0;
        sessionId = null;
        return false;
    }

    private static bool HeaderSessionMatches(HttpContext http, long epoch, string? sessionId) =>
        !string.IsNullOrWhiteSpace(sessionId) &&
        long.TryParse(http.Request.Headers[DriverSessionEpochHeader].FirstOrDefault(),
            NumberStyles.None, CultureInfo.InvariantCulture, out var suppliedEpoch) &&
        suppliedEpoch == epoch &&
        string.Equals(http.Request.Headers[DriverSessionIdHeader].FirstOrDefault(), sessionId,
            StringComparison.Ordinal);
}
