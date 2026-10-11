using System.Security.Claims;

namespace Trip.Application;

// Derives the authenticated Rider identity from server auth context.
// Rider identity NEVER comes from request body/query/header chosen by the
// client (docs/01 §2.3). The canonical claim shape consumed here:
//
//   subject : ClaimTypes.NameIdentifier or "sub"
//   role    : ClaimTypes.Role or "role" must contain "Rider"
//
// Production token issuance/validation is NOT implemented in this Slice
// (AUTH_RUNTIME_DEPENDENCY): this adapter only consumes the principal that
// ASP.NET Core authentication already built. Test hosts inject that principal
// via a test-only scheme; production registers no fake issuer.
public static class RiderIdentity
{
    public const string RiderRole = "Rider";

    public static string? GetRiderId(ClaimsPrincipal user)
    {
        ArgumentNullException.ThrowIfNull(user);
        return user.FindFirstValue(ClaimTypes.NameIdentifier)
            ?? user.FindFirstValue("sub");
    }

    public static bool IsInRiderRole(ClaimsPrincipal user)
    {
        ArgumentNullException.ThrowIfNull(user);
        return user.IsInRole(RiderRole);
    }

    public static bool TryGetAuthenticatedRiderId(ClaimsPrincipal user, out string riderId)
    {
        riderId = string.Empty;
        if (user.Identity?.IsAuthenticated != true)
        {
            return false;
        }

        var id = GetRiderId(user);
        if (string.IsNullOrWhiteSpace(id))
        {
            return false;
        }

        riderId = id;
        return true;
    }
}
