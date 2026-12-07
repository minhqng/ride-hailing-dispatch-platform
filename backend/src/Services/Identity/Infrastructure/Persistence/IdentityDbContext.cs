using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Identity.Infrastructure.Persistence;

// Identity-owned persistence boundary. Owns ONLY account/credential/refresh
// state inside identity_db; no foreign service tables and no cross-service
// writes (docs/01 §2.4).
public sealed class IdentityDbContext : DbContext
{
    public const string ConnectionStringName = "IdentityDatabase";

    public IdentityDbContext(DbContextOptions<IdentityDbContext> options)
        : base(options)
    {
    }

    public DbSet<IdentityAccount> Accounts => Set<IdentityAccount>();
    public DbSet<RefreshToken> RefreshTokens => Set<RefreshToken>();

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<IdentityAccount>(entity =>
        {
            entity.ToTable("identity_accounts");
            entity.HasKey(x => x.AccountId);
            entity.Property(x => x.AccountId).HasColumnName("account_id").HasMaxLength(128);
            entity.Property(x => x.Role).HasColumnName("role").HasMaxLength(16).IsRequired();
            entity.Property(x => x.PasswordHash).HasColumnName("password_hash").IsRequired();
            entity.Property(x => x.PasswordSalt).HasColumnName("password_salt").IsRequired();
            entity.Property(x => x.Iterations).HasColumnName("iterations");
            entity.Property(x => x.Disabled).HasColumnName("disabled");
            entity.Property(x => x.Approved).HasColumnName("approved").HasDefaultValue(true);
            entity.Property(x => x.DisplayName).HasColumnName("display_name").HasMaxLength(100);
            entity.Property(x => x.Phone).HasColumnName("phone").HasMaxLength(32);
            entity.Property(x => x.MfaSecretEncrypted).HasColumnName("mfa_secret_encrypted");
            entity.Property(x => x.MfaEnabled).HasColumnName("mfa_enabled");
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            // P1-2: a contact phone is a mutable, Rider/Driver-editable profile
            // value, so it must stay unique across accounts. Partial index keeps
            // every account that has no phone out of the constraint.
            entity.HasIndex(x => x.Phone)
                .HasDatabaseName("ux_identity_accounts_phone")
                .IsUnique()
                .HasFilter("\"phone\" IS NOT NULL");
        });

        modelBuilder.Entity<RefreshToken>(entity =>
        {
            entity.ToTable("identity_refresh_tokens");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Id).HasColumnName("id");
            entity.Property(x => x.AccountId).HasColumnName("account_id").HasMaxLength(128).IsRequired();
            entity.Property(x => x.TokenHash).HasColumnName("token_hash").HasMaxLength(64).IsRequired();
            entity.Property(x => x.ExpiresAt).HasColumnName("expires_at");
            entity.Property(x => x.RevokedAt).HasColumnName("revoked_at");
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.HasIndex(x => x.TokenHash)
                .HasDatabaseName("ux_identity_refresh_tokens_token_hash").IsUnique();
            entity.HasIndex(x => new { x.AccountId, x.ExpiresAt })
                .HasDatabaseName("ix_identity_refresh_tokens_account_expiry");
            entity.HasOne(x => x.Account).WithMany(x => x.RefreshTokens)
                .HasForeignKey(x => x.AccountId).OnDelete(DeleteBehavior.Cascade);
        });
    }
}

public sealed class IdentityAccount
{
    public string AccountId { get; set; } = "";
    public string Role { get; set; } = "";
    public string PasswordHash { get; set; } = "";
    public string PasswordSalt { get; set; } = "";
    public int Iterations { get; set; }
    public bool Disabled { get; set; }
    /// <summary>
    /// Admin approval gate. Rider accounts are approved at registration;
    /// Driver accounts remain false until an operator approves them. Login is
    /// allowed while pending so the client can show a waiting state, but
    /// driver operations are expected to reject a false claim.
    /// </summary>
    public bool Approved { get; set; } = true;
    public string? DisplayName { get; set; }
    public string? Phone { get; set; }
    public string? MfaSecretEncrypted { get; set; }
    public bool MfaEnabled { get; set; }
    public DateTime CreatedAt { get; set; }
    public DateTime UpdatedAt { get; set; }
    public List<RefreshToken> RefreshTokens { get; set; } = [];
}

public sealed class RefreshToken
{
    public Guid Id { get; set; }
    public string AccountId { get; set; } = "";
    public string TokenHash { get; set; } = "";
    public DateTime ExpiresAt { get; set; }
    public DateTime? RevokedAt { get; set; }
    public DateTime CreatedAt { get; set; }
    public IdentityAccount? Account { get; set; }
}

// Design-time factory for reproducible `dotnet ef` migrations. The connection
// string is never opened during scaffolding (model building only); runtime
// configuration comes from ConnectionStrings:IdentityDatabase.
public sealed class IdentityDbContextFactory : IDesignTimeDbContextFactory<IdentityDbContext>
{
    public IdentityDbContext CreateDbContext(string[] args)
    {
        var options = new DbContextOptionsBuilder<IdentityDbContext>()
            .UseNpgsql("Host=localhost;Database=identity_db;Username=identity_app;Password=design-time-only")
            .Options;
        return new IdentityDbContext(options);
    }
}
