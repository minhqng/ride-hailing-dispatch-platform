namespace Driver.Messaging;

// Readiness signal for the opt-in Driver fact relay. It reports only whether
// the relay currently holds a broker connection; it is not business state and
// never replaces the durable outbox.
public sealed class DriverFactRelayHealth
{
    private int connected;

    public bool Connected => Volatile.Read(ref connected) == 1;

    public void MarkConnected() => Volatile.Write(ref connected, 1);

    public void MarkDisconnected() => Volatile.Write(ref connected, 0);
}
