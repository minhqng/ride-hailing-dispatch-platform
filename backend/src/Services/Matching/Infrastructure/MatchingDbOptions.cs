namespace Matching.Infrastructure;

/// <summary>
/// Owned-database boundary for Matching Service (B-W03-02).
/// No Driver DB credentials here by construction.
/// PROVISIONAL: connection-string shape needs C review with client packages.
/// </summary>
public sealed record MatchingDbOptions
{
    public const string ConnectionStringName = "MatchingDatabase";
    public string Host { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_HOST") ?? "postgres";
    public string Database { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_DB_MATCHING") ?? "matching_db";
    public string Username { get; init; } = "matching_app";
    public string ConnectionString =>
        $"Host={Host};Database={Database};Username={Username};Include Error Detail=true";
}

/// <summary>
/// Redis boundary (B-W03-02). Derived projection only, never authority.
/// Client wiring arrives with C-approved packages.
/// </summary>
public sealed record MatchingRedisOptions
{
    public string Host { get; init; } = Environment.GetEnvironmentVariable("REDIS_HOST") ?? "redis";
    public int Port { get; init; } = 6379;
    public string Endpoint => $"{Host}:{Port}";
}
