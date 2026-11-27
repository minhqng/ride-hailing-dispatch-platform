using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Authorization.Policy;
using RideHailing.Security;

namespace Trip.Api;

// Production authorization-failure shaping: the Rider policy is enforced by
// AuthorizationMiddleware (RequireAuthorization("Rider")), but the default
// challenge/forbid responses are empty status codes. This handler keeps the
// stable error envelope (code + RetryDirective, no internals) for 401/403
// even when no production authentication handler has run yet. It introduces
// no authentication mechanism and no test hooks.
public sealed class RideAuthResultHandler : IAuthorizationMiddlewareResultHandler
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
            await context.Response.WriteAsJsonAsync(new ErrorEnvelope(
                ErrorCodes.Unauthenticated,
                "Authentication is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                context.TraceIdentifier)).ConfigureAwait(false);
            return;
        }

        if (authorizeResult.Forbidden)
        {
            var unapprovedDriver = RequiresDriverPolicy(context) &&
                DriverApproval.IsAuthenticatedDriver(context.User) &&
                !DriverApproval.IsApproved(context.User);
            context.Response.StatusCode = StatusCodes.Status403Forbidden;
            context.Response.ContentType = "application/json";
            await context.Response.WriteAsJsonAsync(new ErrorEnvelope(
                unapprovedDriver ? DriverApproval.ErrorCode : ErrorCodes.Forbidden,
                unapprovedDriver ? DriverApproval.ForbiddenMessage : "The Rider role is required.",
                RetryDirectives.ReauthOrUserAction,
                null,
                context.TraceIdentifier)).ConfigureAwait(false);
            return;
        }

        await _fallback.HandleAsync(next, context, policy, authorizeResult).ConfigureAwait(false);
    }

    private static bool RequiresDriverPolicy(HttpContext context) =>
        context.GetEndpoint()?.Metadata.GetOrderedMetadata<IAuthorizeData>()
            .Any(metadata => string.Equals(metadata.Policy, "Driver", StringComparison.Ordinal)) == true;
}
