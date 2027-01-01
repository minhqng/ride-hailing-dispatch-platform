extern alias DriverSvc;

using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using Options = DriverSvc::DriverMatchingRelay.IsolatedRelayOptions;

namespace DriverMatching.Integration;

/// <summary>Holds a real broker Basic.Ack and subsequent traffic, without closing TCP.</summary>
internal sealed class RelayAckProxy : IAsyncDisposable
{
    private readonly TcpListener listener = new(IPAddress.Loopback, 0);
    private readonly CancellationTokenSource stopping = new();
    private readonly Task running;
    private TcpClient? client;
    private TcpClient? server;
    public TaskCompletionSource Ack { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    public int Port => ((IPEndPoint)listener.LocalEndpoint).Port;

    public RelayAckProxy(Options target, bool disconnect = false)
    {
        listener.Start();
        running = RunAsync(target, disconnect);
    }

    private async Task RunAsync(Options target, bool disconnect)
    {
        try
        {
            client = await listener.AcceptTcpClientAsync(stopping.Token);
            server = new TcpClient();
            await server.ConnectAsync(target.Host, target.Port, stopping.Token);
            var upstream = PumpAsync();
            var downstream = FilterAsync();
            await Task.WhenAll(upstream, downstream);

            async Task PumpAsync()
            {
                try { await client.GetStream().CopyToAsync(server.GetStream(), stopping.Token); }
                catch (Exception ex) when (stopping.IsCancellationRequested && ex is IOException or OperationCanceledException or ObjectDisposedException) { }
            }

            async Task FilterAsync()
            {
                try
                {
                    var source = server.GetStream(); var destination = client.GetStream();
                    while (!stopping.IsCancellationRequested)
                    {
                        var header = new byte[7];
                        await source.ReadExactlyAsync(header, stopping.Token);
                        var size = BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(3));
                        var body = new byte[checked((int)size + 1)];
                        await source.ReadExactlyAsync(body, stopping.Token);
                        if (header[0] == 1 && size >= 4 && body[0] == 0 && body[1] == 60 && body[2] == 0 && body[3] == 80)
                        {
                            Ack.TrySetResult();
                            if (disconnect)
                            {
                                stopping.Cancel(); client.Close(); server.Close();
                                return;
                            }
                            await Task.Delay(Timeout.Infinite, stopping.Token);
                        }
                        await destination.WriteAsync(header, stopping.Token);
                        await destination.WriteAsync(body, stopping.Token);
                    }
                }
                catch (Exception ex) when (stopping.IsCancellationRequested && ex is IOException or OperationCanceledException or ObjectDisposedException) { }
            }
        }
        catch (Exception ex) when (stopping.IsCancellationRequested && ex is IOException or OperationCanceledException or ObjectDisposedException or SocketException) { }
    }

    public async ValueTask DisposeAsync()
    {
        stopping.Cancel(); listener.Stop(); client?.Dispose(); server?.Dispose();
        await running;
        stopping.Dispose();
    }
}
