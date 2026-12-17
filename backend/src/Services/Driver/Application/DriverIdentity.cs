using System.Security.Claims;

namespace Driver.Application;

// Derives the authenticated Driver identity from the server auth context, never from
// request body/query/header values chosen by the client. Claims consumed:
//
//   subject : ClaimTypes.NameIdentifier or "sub"
//   role    : ClaimTypes.Role or "role" must contain "Driver"
//
// This adapter only consumes the principal that ASP.NET Core authentication built.
public static class DriverIdentity
{
    public const string DriverRole = "Driver";

    /// <summary>
    /// Development role for the internal cleanup endpoint. It alone does not authorize
    /// authenticated Driver lifecycle commands.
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

        // Defense in depth: role is enforced at routing, but the adapter must not mint a
        // Driver id for a non-Driver principal if the policy is misconfigured or bypassed.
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
