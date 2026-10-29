using System.Security.Cryptography;
using System.Text;

namespace Trip.Application;

/// <summary>
/// Deterministic identities for the W11 replacement transport. Both the
/// admission row and the outbox message derive from the exact superseded
/// reservation, so redelivery/recovery can only ever reproduce the same
/// logical command.
/// </summary>
public static class TripReplacementIdentity
{
    public static Guid SourceOperationId(Guid tripId, Guid reservationId) =>
        new(SHA256.HashData(Encoding.UTF8.GetBytes(
            $"trip/replacement/v1/{tripId:D}/{reservationId:D}"))[..16]);

    public static string OutboxIntent(Guid reservationId) => $"rescue-replacement/{reservationId:D}";
}
