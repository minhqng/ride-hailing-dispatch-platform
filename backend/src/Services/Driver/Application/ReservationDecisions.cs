using System.Buffers.Binary;
using System.Security.Cryptography;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

namespace Driver.Application;

/// <summary>Driver-owned permanent negative evidence. The reservation lock precedes
/// every Driver row lock, including missing-row decisions and outcome queries.</summary>
internal static class ReservationDecisions
{
    internal sealed record Rejected(string DriverId, Guid TripId, Guid ReservationId,
        int ExpectedVersion, string Reason);

    internal static async Task LockAsync(DriverDbContext db, Guid reservationId, CancellationToken ct)
    {
        // SHA-256 of the canonical UUID has stable cross-process byte order.
        // A rare 64-bit collision only serializes unrelated reservations.
        var digest = SHA256.HashData(System.Text.Encoding.ASCII.GetBytes(reservationId.ToString("D")));
        var key = BinaryPrimitives.ReadInt64BigEndian(digest);
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock({key})", ct);
    }

    internal static async Task<Rejected?> ReadAsync(DriverDbContext db, Guid reservationId, CancellationToken ct)
    {
        await using var command = db.Database.GetDbConnection().CreateCommand();
        command.Transaction = db.Database.CurrentTransaction!.GetDbTransaction();
        command.CommandText = "SELECT driver_id, trip_id, expected_version, reason FROM driver_reservation_decisions WHERE reservation_id = $1";
        var parameter = command.CreateParameter();
        parameter.Value = reservationId;
        command.Parameters.Add(parameter);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new(reader.GetString(0), reader.GetGuid(1), reservationId, reader.GetInt32(2), reader.GetString(3))
            : null;
    }

    internal static Task<int> InsertAsync(DriverDbContext db, ReserveDriverRequest request, string reason,
        DateTime now, CancellationToken ct) => db.Database.ExecuteSqlInterpolatedAsync($"""
        INSERT INTO driver_reservation_decisions (reservation_id, driver_id, trip_id, expected_version, reason, decided_at)
        VALUES ({request.ReservationId}, {request.DriverId}, {request.TripId}, {request.ExpectedVersion}, {reason}, {now})
        """, ct);
}
