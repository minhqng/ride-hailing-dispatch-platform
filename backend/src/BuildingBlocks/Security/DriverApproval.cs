using System.Security.Claims;

namespace RideHailing.Security;

// Identity emits driverApproved as a boolean claim on every access token. A
// pending Driver may authenticate (to render the waiting state) but must never
// reach Driver, Gateway Driver/Trip proxy, or Trip Driver operational routes.
// Service identities do not carry the Driver role and are unaffected.
public static class DriverApproval
{
    public const string ClaimType = "driverApproved";
    public const string ErrorCode = "DRIVER_NOT_APPROVED";
    public const string ForbiddenMessage = "This Driver account is not approved for operations.";

    public static bool IsApproved(ClaimsPrincipal user)
    {
        ArgumentNullException.ThrowIfNull(user);
        var values = user.FindAll(ClaimType)
            .Select(claim => claim.Value)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToArray();
        // Ambiguous/missing claims fail closed; bool parsing accepts the
        // lowercase JSON boolean and the capitalized JWT-handler form.
        return values.Length == 1 && bool.TryParse(values[0], out var approved) && approved;
    }

    public static bool IsAuthenticatedDriver(ClaimsPrincipal user) =>
        user.Identity?.IsAuthenticated == true && user.IsInRole("Driver");
}
