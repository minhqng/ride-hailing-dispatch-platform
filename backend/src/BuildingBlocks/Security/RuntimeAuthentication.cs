using System.Globalization;
using System.Security.Claims;
using Microsoft.AspNetCore.Authorization;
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

    public static bool SessionMatches(ClaimsPrincipal user, long epoch, string? sessionId) =>
        long.TryParse(user.FindFirstValue("driver_session_epoch"), NumberStyles.None,
            CultureInfo.InvariantCulture, out var suppliedEpoch) && suppliedEpoch == epoch &&
        !string.IsNullOrWhiteSpace(sessionId) && user.FindFirstValue("driver_session_id") == sessionId;
}
