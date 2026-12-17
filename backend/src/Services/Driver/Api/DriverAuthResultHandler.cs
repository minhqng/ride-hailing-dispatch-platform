using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Authorization.Policy;
using RideHailing.Security;

namespace Driver.Api;

// Shapes 401/403 responses into the stable error envelope (code + message, no internals).
// The Driver policy is enforced by AuthorizationMiddleware; the default challenge/forbid
// responses would otherwise be empty status codes.
public sealed class DriverAuthResultHandler : IAuthorizationMiddlewareResultHandler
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
            await context.Response.WriteAsJsonAsync(new
            {
                code = "UNAUTHENTICATED",
                message = "Authentication is required.",
            }).ConfigureAwait(false);
            return;
        }

        if (authorizeResult.Forbidden)
        {
            var unapprovedDriver = RequiresDriverPolicy(context) &&
                DriverApproval.IsAuthenticatedDriver(context.User) &&
                !DriverApproval.IsApproved(context.User);
            context.Response.StatusCode = StatusCodes.Status403Forbidden;
            context.Response.ContentType = "application/json";
            await context.Response.WriteAsJsonAsync(new
            {
                code = unapprovedDriver ? DriverApproval.ErrorCode : "FORBIDDEN",
                message = unapprovedDriver
                    ? DriverApproval.ForbiddenMessage
                    : "The Driver role is required.",
            }).ConfigureAwait(false);
            return;
        }

        await _fallback.HandleAsync(next, context, policy, authorizeResult).ConfigureAwait(false);
    }

    private static bool RequiresDriverPolicy(HttpContext context) =>
        context.GetEndpoint()?.Metadata.GetOrderedMetadata<IAuthorizeData>()
            .Any(metadata => string.Equals(metadata.Policy, "Driver", StringComparison.Ordinal)) == true;
}
