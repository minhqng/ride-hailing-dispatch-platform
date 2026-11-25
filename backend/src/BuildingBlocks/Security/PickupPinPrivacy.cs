using System.Diagnostics;
using System.Text.RegularExpressions;

namespace RideHailing.Security;

/// <summary>
/// C-owned telemetry guard for Pickup PIN secrecy. It is intentionally
/// conservative about field names and numeric values: a clear PIN is a
/// short numeric secret, never a durable account credential. A/D can call
/// these helpers at log, trace, FCM and analytics boundaries.
/// </summary>
public static class PickupPinPrivacy
{
    private static readonly Regex NumericSecret = new(
        @"(?<!\d)\d{4,8}(?!\d)", RegexOptions.Compiled | RegexOptions.CultureInvariant);

    private static readonly Regex NameSeparators = new(
        @"[^A-Za-z0-9]+", RegexOptions.Compiled | RegexOptions.CultureInvariant);

    public static bool IsSecretFieldName(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return false;
        var tokens = NameSeparators.Split(name)
            .Where(token => token.Length > 0)
            .Select(token => token.ToLowerInvariant())
            .ToArray();
        if (tokens.Any(token => token is "pin" or "pincode" or "clearpin" or "pickuppin" or "challengepin" or "otp"))
            return true;

        var compact = string.Concat(tokens);
        return compact.Contains("pickuppin", StringComparison.Ordinal) ||
               compact.Contains("challengepin", StringComparison.Ordinal) ||
               compact.Contains("clearpin", StringComparison.Ordinal) ||
               compact.Contains("verificationcode", StringComparison.Ordinal) ||
               (compact.Contains("secret", StringComparison.Ordinal) &&
                (compact.Contains("pickup", StringComparison.Ordinal) || compact.Contains("challenge", StringComparison.Ordinal)));
    }

    public static bool ContainsNumericSecret(string? value) =>
        !string.IsNullOrEmpty(value) && NumericSecret.IsMatch(value);

    public static string RedactNumericSecrets(string value)
    {
        ArgumentNullException.ThrowIfNull(value);
        return NumericSecret.Replace(value, "[REDACTED]");
    }

    public static void EnsureNoClearPin(string sink, string? value)
    {
        if (ContainsNumericSecret(value))
            throw new InvalidOperationException($"Clear PIN-like numeric value detected in {sink}.");
    }

    /// <summary>Fails closed when a trace attribute or baggage item carries a PIN.</summary>
    public static void EnsureNoClearPin(Activity activity)
    {
        ArgumentNullException.ThrowIfNull(activity);
        foreach (var tag in activity.TagObjects)
            if (IsSecretFieldName(tag.Key) && tag.Value is not null)
                throw new InvalidOperationException($"Clear PIN-like trace attribute detected: {tag.Key}.");
        foreach (var baggage in activity.Baggage)
            if (IsSecretFieldName(baggage.Key) && !string.IsNullOrWhiteSpace(baggage.Value))
                throw new InvalidOperationException($"Clear PIN-like trace baggage detected: {baggage.Key}.");
    }
}
