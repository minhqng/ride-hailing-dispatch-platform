using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Testcontainers.PostgreSql;

namespace Identity.Tests;

/// <summary>
/// One real PostgreSQL container, one real Identity host (the actual Program
/// entrypoint) configured with the production slice. The host applies the
/// migration at startup, so every test exercises migrated schema.
/// </summary>
public sealed class IdentityTestHost : IAsyncLifetime
{
    public const string Issuer = "identity-production-test-issuer";
    public const string Audience = "identity-production-test-api";
    public const string SigningKey = "identity-production-test-signing-key-at-least-32-bytes";
    public const string AdminKey = "identity-production-test-admin-key";
    public static readonly string MfaEncryptionKey =
        Convert.ToBase64String(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32));

    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("identity_db")
        .WithUsername("identity_app")
        .WithPassword("identity-test-only")
        .Build();

    private WebApplicationFactory<Program>? _factory;

    public HttpClient Client { get; private set; } = null!;

    public WebApplicationFactory<Program> Factory =>
        _factory ?? throw new InvalidOperationException("Test host has not started.");

    public async Task InitializeAsync()
    {
        await _container.StartAsync().ConfigureAwait(false);

        _factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.UseSetting("Authentication:Issuer", Issuer);
            builder.UseSetting("Authentication:Audience", Audience);
            builder.UseSetting("Authentication:SigningKey", SigningKey);
            builder.UseSetting("ConnectionStrings:IdentityDatabase", _container.GetConnectionString());
            builder.UseSetting("Identity:Production:Enabled", "true");
            builder.UseSetting("Identity:Production:AdminKey", AdminKey);
            builder.UseSetting("Identity:Production:MfaEncryptionKey", MfaEncryptionKey);
            builder.UseSetting("Identity:Database:MigrateOnStartup", "true");
        });

        // Boots the real host and applies the initial migration.
        Client = _factory.CreateClient();
    }

    public async Task DisposeAsync()
    {
        if (_factory is not null) await _factory.DisposeAsync().ConfigureAwait(false);
        await _container.DisposeAsync().ConfigureAwait(false);
    }
}
