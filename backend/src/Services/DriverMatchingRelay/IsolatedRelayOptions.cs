using System.Text.RegularExpressions;

namespace DriverMatchingRelay;

/// <summary>Only a disposable local sink is supported. No production mode exists.</summary>
public sealed record IsolatedRelayOptions
{
    public const string EnvironmentName = "OutboxRelayIsolatedTest";
    public bool Enabled { get; init; }
    public string Host { get; init; } = "";
    public int Port { get; init; }
    public string UserName { get; init; } = "";
    public string Password { get; init; } = "";
    public string IsolationId { get; init; } = "";
    public string VirtualHost { get; init; } = "";
    public string Exchange { get; init; } = "";
    public string RoutingKey { get; init; } = "";
    public string[] ApprovedEvents { get; init; } = [];
    public int ScanLimit { get; init; } = 64;
    public int MaxAttempts { get; init; } = 3;
    public int LeaseSeconds { get; init; } = 30;
    public int PublishSeconds { get; init; } = 5;
    public int CleanupSeconds { get; init; } = 15;
    public int StopSeconds { get; init; } = 30;
    public int SettlementSeconds { get; init; } = 3;
    public int RetrySeconds { get; init; } = 5;
    public int PollMilliseconds { get; init; } = 500;

    public void Validate(string environment, IReadOnlySet<string> ownedEvents)
    {
        if (!Enabled) return;
        var prefix = "b-relay-test-" + IsolationId;
        if (environment != EnvironmentName || !Regex.IsMatch(IsolationId, "\\A[a-f0-9]{32}\\z") ||
            Host is not ("localhost" or "127.0.0.1" or "::1" or "host.docker.internal") ||
            Port is < 1 or > 65535 || string.IsNullOrWhiteSpace(UserName) || string.IsNullOrWhiteSpace(Password) ||
            VirtualHost != prefix || Exchange != prefix || RoutingKey != prefix + ".sink" ||
            ApprovedEvents.Length == 0 || ApprovedEvents.Distinct(StringComparer.Ordinal).Count() != ApprovedEvents.Length ||
            ApprovedEvents.Any(e => !ownedEvents.Contains(e)) || ScanLimit is < 1 or > 100 ||
            MaxAttempts is < 1 or > 100 || LeaseSeconds is < 1 or > 3600 || PublishSeconds is < 1 or > 30 ||
            SettlementSeconds is < 1 or > 10 || RetrySeconds is < 1 or > 3600 ||
            CleanupSeconds < 5 + 2 * PublishSeconds || CleanupSeconds > 300 ||
            StopSeconds < PublishSeconds + CleanupSeconds + SettlementSeconds + 2 || StopSeconds > 3600 ||
            PollMilliseconds is < 100 or > 10000 || PublishSeconds + SettlementSeconds + 2 >= LeaseSeconds)
            throw new InvalidOperationException("Invalid isolated Outbox relay configuration.");
    }
}
