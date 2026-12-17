using Trip.Infrastructure.Execution;

namespace Trip.Tests.Integration;

internal sealed class ScriptedDriverAuthority : IDriverReleaseAuthority
{
    private readonly object _gate = new();
    private readonly List<DriverReleaseVerdict> _script;
    private int _scriptIndex;

    public ScriptedDriverAuthority(params DriverReleaseVerdict[] script) => _script = [.. script];

    public int CrashOnCall { get; init; } = -1;

    /// <summary>Thrown as the crash fault itself (default: transport outage).</summary>
    public Exception? CrashFault { get; init; }

    public List<DriverReleaseInvocation> Calls { get; } = [];
    public int ReleasedCommits { get; private set; }

    public Task<DriverReleaseVerdict> ReleaseAsync(
        DriverReleaseInvocation invocation, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            Calls.Add(invocation);
            if (Calls.Count == CrashOnCall)
            {
                throw CrashFault ?? new HttpRequestException(
                    "cleanup transport fault (simulated executor crash before any verdict)");
            }

            if (_scriptIndex < _script.Count)
            {
                var verdict = _script[_scriptIndex++];
                if (verdict is DriverReleaseVerdict.Released)
                {
                    ReleasedCommits++;
                }
                return Task.FromResult(verdict);
            }
        }
        return Task.FromResult<DriverReleaseVerdict>(
            new DriverReleaseVerdict.Unknown("script exhausted"));
    }
}

internal sealed class ScriptedPaymentAuthority : IPaymentVoidAuthority
{
    private readonly object _gate = new();
    private readonly List<PaymentVoidVerdict> _script;
    private int _scriptIndex;

    public ScriptedPaymentAuthority(params PaymentVoidVerdict[] script) => _script = [.. script];

    public List<PaymentVoidInvocation> Calls { get; } = [];
    public int VoidedEffects { get; private set; }

    public Task<PaymentVoidVerdict> VoidAsync(
        PaymentVoidInvocation invocation, CancellationToken cancellationToken)
    {
        lock (_gate)
        {
            Calls.Add(invocation);
            if (_scriptIndex < _script.Count)
            {
                var verdict = _script[_scriptIndex++];
                if (verdict is PaymentVoidVerdict.Voided)
                {
                    VoidedEffects++;
                }
                return Task.FromResult(verdict);
            }
        }
        return Task.FromResult<PaymentVoidVerdict>(
            new PaymentVoidVerdict.Unknown("script exhausted"));
    }
}
