namespace Driver.Infrastructure.Persistence;

public sealed class DriverRuntimeOperation
{
    public Guid OperationId { get; set; }
    public string CommandJson { get; set; } = "";
    public string Kind { get; set; } = "";
    public string DriverId { get; set; } = "";
    public Guid ReservationId { get; set; }
    public int Version { get; set; }
    public DateTime CommittedAt { get; set; }
}
