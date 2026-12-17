namespace Driver.Infrastructure;

/// <summary>
/// Owned-database boundary for Driver Service. Reads connection config from the
/// environment; no business logic.
/// </summary>
public sealed record DriverDbOptions
{
    public string Host { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_HOST") ?? "postgres";
    public string Database { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_DB_DRIVER") ?? "driver_db";
    public string Username { get; init; } = "driver_app";
    public string ConnectionString =>
        $"Host={Host};Database={Database};Username={Username};Include Error Detail=true";
}
