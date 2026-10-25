using System.Security.Claims;

namespace Trip.Application;

// Derives the authenticated Driver identity from server auth context for
// Trip-owned Driver commands (W11 ReportUnableToPickup). Driver identity NEVER
// comes from request body/query/header chosen by the client (docs/01 §2.3).
//
// The canonical claim shape mirrors RiderIdentity:
//
//   subject : ClaimTypes.NameIdentifier or "sub"
//   role    : ClaimTypes.Role or "role" must contain "Driver"
//
// Production token issuance/validation is not part of this Slice
// (AUTH_RUNTIME_DEPENDENCY): this adapter only consumes the principal that
// ASP.NET Core authentication already built. Test hosts inject that principal
// via a test-only scheme; production registers no fake issuer.
public static class DriverIdentity
{
    public const string DriverRole = "Driver";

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

        var id = GetDriverId(user);
        if (string.IsNullOrWhiteSpace(id))
        {
            return false;
        }

        driverId = id;
        return true;
    }
}
