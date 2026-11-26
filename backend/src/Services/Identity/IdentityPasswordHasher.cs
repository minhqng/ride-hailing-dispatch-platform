using System.Security.Cryptography;
using System.Text;

namespace Identity;

/// <summary>
/// PBKDF2-HMAC-SHA512 password hashing. Every account has its own random salt
/// and stores the iteration count so parameters can be raised later without a
/// flag day. Verification is a fixed-time comparison of the derived bytes.
/// </summary>
public sealed class IdentityPasswordHasher
{
    public const string Algorithm = "PBKDF2-HMAC-SHA512";
    public const int DefaultIterations = 210_000;
    public const int MinimumIterations = 210_000;
    public const int MaximumIterations = 1_000_000;

    private const int SaltSize = 16;
    private const int HashSize = 32;

    // A stable dummy salt/hash used when the account does not exist. It makes
    // unknown-account and wrong-password paths do the same PBKDF2 work.
    private static readonly byte[] DummySalt = SHA256.HashData(
        Encoding.UTF8.GetBytes("identity-dummy-salt-not-a-secret"));
    private static readonly byte[] DummyHash = Derive(
        "identity-dummy-password-not-a-secret", DummySalt, DefaultIterations);

    public PasswordHashResult Hash(string password, int iterations)
    {
        ArgumentNullException.ThrowIfNull(password);
        var effective = Math.Clamp(iterations, MinimumIterations, MaximumIterations);
        var salt = RandomNumberGenerator.GetBytes(SaltSize);
        var hash = Derive(password, salt, effective);
        return new PasswordHashResult(
            Convert.ToBase64String(hash),
            Convert.ToBase64String(salt),
            effective);
    }

    public bool Verify(string password, string? hashBase64, string? saltBase64, int iterations)
    {
        if (string.IsNullOrEmpty(password) || string.IsNullOrWhiteSpace(hashBase64) ||
            string.IsNullOrWhiteSpace(saltBase64) || iterations is < 1 or > MaximumIterations)
            return false;

        byte[] hash;
        byte[] salt;
        try
        {
            hash = Convert.FromBase64String(hashBase64);
            salt = Convert.FromBase64String(saltBase64);
        }
        catch (FormatException)
        {
            return false;
        }

        if (hash.Length == 0 || salt.Length == 0) return false;
        var derived = Derive(password, salt, iterations, hash.Length);
        return CryptographicOperations.FixedTimeEquals(hash, derived);
    }

    /// <summary>Runs one dummy verification for a missing account.</summary>
    public void VerifyDummy(string password)
    {
        var derived = Derive(password, DummySalt, DefaultIterations, DummyHash.Length);
        _ = CryptographicOperations.FixedTimeEquals(derived, DummyHash);
    }

    private static byte[] Derive(string password, byte[] salt, int iterations,
        int outputLength = HashSize) =>
        Rfc2898DeriveBytes.Pbkdf2(
            Encoding.UTF8.GetBytes(password), salt, iterations,
            HashAlgorithmName.SHA512, outputLength);
}

public sealed record PasswordHashResult(string Hash, string Salt, int Iterations);
