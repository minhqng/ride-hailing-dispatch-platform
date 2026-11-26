using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Authorization.Policy;

namespace Matching.Api;

/// <summary>
/// Stable 401/403 envelope for Matching mobile read edges. The default
/// challenge/forbid response is an empty status; keeping a JSON envelope makes
/// the nearby API consistent with the other mobile authorities. This handler
/// adds no authentication mechanism: the configured bearer validator remains
/// the only way to obtain a principal.
/// </summary>
public sealed class MatchingAuthResultHandler : IAuthorizationMiddlewareResultHandler
{
    private readonly AuthorizationMiddlewareResultHandler _fallback = new();

    public async Task HandleAsync(
        RequestDelegate next,
        HttpContext context,
        AuthorizationPolicy policy,
        PolicyAuthorizationResult authorizeResult)
    {
        if (authorizeResult.Challenged)
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            context.Response.ContentType = "application/json";
            await context.Response.WriteAsJsonAsync(new NearbyError(
                "UNAUTHENTICATED",
                "Authentication is required.",
                "REAUTH_OR_USER_ACTION",
                context.TraceIdentifier)).ConfigureAwait(false);
            return;
        }

        if (authorizeResult.Forbidden)
        {
            context.Response.StatusCode = StatusCodes.Status403Forbidden;
            context.Response.ContentType = "application/json";
            await context.Response.WriteAsJsonAsync(new NearbyError(
                "FORBIDDEN",
                "The Rider role is required.",
                "REAUTH_OR_USER_ACTION",
                context.TraceIdentifier)).ConfigureAwait(false);
            return;
        }

        await _fallback.HandleAsync(next, context, policy, authorizeResult).ConfigureAwait(false);
    }
}
