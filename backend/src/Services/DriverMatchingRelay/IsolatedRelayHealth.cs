namespace DriverMatchingRelay;

public sealed class IsolatedRelayHealth
{
    private string status = "starting";
    public string Status { get => Volatile.Read(ref status); set => Volatile.Write(ref status, value); }
    public bool Ready => Status is "Confirmed" or "idle";
}
