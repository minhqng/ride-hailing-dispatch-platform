namespace Driver.Infrastructure;

/// <summary>
/// Owned-database boundary for Driver Service (B-W03-01).
/// Reads connection config from environment; no business logic.
/// PROVISIONAL: Npgsql/EF wiring + `Include Error Detail` value need C review.
/// Actual client packages arrive with C-approved Directory.Packages.props (owner: C).
/// </summary>
public sealed record DriverDbOptions
{
    public string Host { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_HOST") ?? "postgres";
    public string Database { get; init; } = Environment.GetEnvironmentVariable("POSTGRES_DB_DRIVER") ?? "driver_db";
    public string Username { get; init; } = "driver_app";
    public string ConnectionString =>
        $"Host={Host};Database={Database};Username={Username};Include Error Detail=true";
}
