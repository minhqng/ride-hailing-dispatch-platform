namespace Matching.Infrastructure;

/// <summary>Owned-database boundary for Matching. No Driver DB credentials by construction.</summary>
public sealed record MatchingDbOptions
{
    public const string ConnectionStringName = "MatchingDatabase";
    public string Host { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_HOST") ?? "postgres";
    public string Database { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_DB_MATCHING") ?? "matching_db";
    public string Username { get; init; } = "matching_app";
    public string ConnectionString =>
        $"Host={Host};Database={Database};Username={Username};Include Error Detail=true";
}

/// <summary>Redis boundary. Derived projection only, never authority.</summary>
public sealed record MatchingRedisOptions
{
    public string Host { get; init; } = Environment.GetEnvironmentVariable("REDIS_HOST") ?? "redis";
    public int Port { get; init; } = 6379;
    public string Endpoint => $"{Host}:{Port}";
}
