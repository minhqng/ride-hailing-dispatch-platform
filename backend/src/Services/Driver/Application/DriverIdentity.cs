using System.Security.Claims;

namespace Driver.Application;

// Derives the authenticated Driver identity from server auth context.
// Driver identity NEVER comes from request body/query/header chosen by the
// client (docs/01 §2.3). The canonical claim shape consumed here:
//
//   subject : ClaimTypes.NameIdentifier or "sub"
//   role    : ClaimTypes.Role or "role" must contain "Driver"
//
// Production token issuance/validation is NOT implemented in this Slice
// (AUTH_RUNTIME_DEPENDENCY): this adapter only consumes the principal that
// ASP.NET Core authentication already built. Test hosts inject that principal
// via a test-only scheme; production registers no fake issuer.
public static class DriverIdentity
{
    public const string DriverRole = "Driver";

    /// <summary>
    /// Development proof role for the internal cleanup endpoint. Production
    /// service authorization remains an external dependency. This role alone
    /// does not authorize authenticated Driver lifecycle commands.
    /// </summary>
    public const string CleanupExecutorRole = "CleanupExecutor";

    public static string? GetDriverId(ClaimsPrincipal user)
    {
        ArgumentNullException.ThrowIfNull(user);
        return user.FindFirstValue(ClaimTypes.NameIdentifier)
            ?? user.FindFirstValue("sub");
    }

    public static bool IsInDriverRole(ClaimsPrincipal user)
    {
        ArgumentNullException.ThrowIfNull(user);
        return user.IsInRole(DriverRole);
    }

    public static bool TryGetAuthenticatedDriverId(ClaimsPrincipal user, out string driverId)
    {
        driverId = string.Empty;
        if (user.Identity?.IsAuthenticated != true)
        {
            return false;
        }

        // Defense-in-depth (F-07): role is enforced at routing by
        // RequireAuthorization("Driver"), but the identity adapter must not
        // mint a Driver id for a non-Driver principal even if the policy is
        // misconfigured or bypassed.
        if (!IsInDriverRole(user))
        {
            return false;
        }

        var id = GetDriverId(user);
        if (string.IsNullOrWhiteSpace(id))
        {
            return false;
        }

        driverId = id;
        return true;
    }
}
