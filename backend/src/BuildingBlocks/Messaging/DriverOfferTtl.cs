using System.Globalization;
using Microsoft.Extensions.Configuration;

namespace RideHailing.Messaging;

/// <summary>
/// One shared definition of the server-owned current-offer window. Trip and
/// Driver must resolve exactly the same value: Trip derives <c>expiresAt</c>
/// from Driver's authoritative <c>reservedAt</c>, and Driver refuses Accept
/// after the same deadline. An absent setting keeps the documented default;
/// a present but invalid or out-of-range setting fails startup instead of
/// silently deploying mismatched windows.
/// </summary>
public static class DriverOfferTtl
{
    public const string ConfigurationKey = "DriverOffer:TtlSeconds";
    public const int DefaultSeconds = 30;
    public const int MinSeconds = 1;
    public const int MaxSeconds = 300;

    public static int Resolve(IConfiguration configuration)
    {
        ArgumentNullException.ThrowIfNull(configuration);
        var raw = configuration[ConfigurationKey];
        if (string.IsNullOrWhiteSpace(raw)) return DefaultSeconds;
        if (!int.TryParse(raw, NumberStyles.None, CultureInfo.InvariantCulture, out var seconds) ||
            seconds is < MinSeconds or > MaxSeconds)
            throw new InvalidOperationException(
                $"{ConfigurationKey} must be an integer between {MinSeconds} and {MaxSeconds} seconds; received '{raw}'.");
        return seconds;
    }

    /// <summary>Call once during host construction so a bad deployment fails fast.</summary>
    public static void ValidateAtStartup(IConfiguration configuration) => _ = Resolve(configuration);
}
