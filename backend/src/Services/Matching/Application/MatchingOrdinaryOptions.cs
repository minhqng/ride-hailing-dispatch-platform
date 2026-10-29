namespace Matching.Application;

/// <summary>Opt-in production matching execution. Default deny.</summary>
public sealed record MatchingOrdinaryOptions
{
    public bool Enabled { get; init; }
    public int PollMilliseconds { get; init; } = 1000;
    public int BatchSize { get; init; } = 20;
    public int MaxStartsPerPass { get; init; } = 20;
    public int PassBudgetSeconds { get; init; } = 30;

    public void Validate()
    {
        if (!Enabled) return;
        if (PollMilliseconds is < 250 or > 30000) throw new InvalidOperationException("Matching:Ordinary:PollMilliseconds is invalid.");
        if (BatchSize is < 1 or > 100) throw new InvalidOperationException("Matching:Ordinary:BatchSize is invalid.");
        if (MaxStartsPerPass is < 1 or > 100) throw new InvalidOperationException("Matching:Ordinary:MaxStartsPerPass is invalid.");
        if (PassBudgetSeconds is < 1 or > 300) throw new InvalidOperationException("Matching:Ordinary:PassBudgetSeconds is invalid.");
    }
}
