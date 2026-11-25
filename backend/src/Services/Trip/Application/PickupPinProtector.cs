using Microsoft.AspNetCore.DataProtection;

namespace Trip.Application;

/// <summary>
/// Protects the short-lived clear PIN at rest. The clear value exists only in
/// the authenticated Rider response and the Driver verification comparison;
/// it is never logged, traced or persisted in plaintext.
/// </summary>
public sealed class PickupPinProtector
{
    private readonly IDataProtector _protector;

    public PickupPinProtector(IDataProtectionProvider provider)
    {
        ArgumentNullException.ThrowIfNull(provider);
        _protector = provider.CreateProtector("Trip.PickupChallenge.Pin.v1");
    }

    public string Protect(string pin)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(pin);
        return _protector.Protect(pin);
    }

    public string Unprotect(string protectedPin)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(protectedPin);
        return _protector.Unprotect(protectedPin);
    }
}
