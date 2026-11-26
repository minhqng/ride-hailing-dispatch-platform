using System.Security.Cryptography;
using System.Text;

namespace Identity;

/// <summary>
/// AES-256-GCM protection for TOTP secrets at rest. The account ID is bound as
/// associated data so a ciphertext cannot be moved between accounts. The key is
/// supplied only through configuration/environment (base64, 32 bytes) and is
/// never committed.
/// </summary>
public sealed class MfaSecretProtector
{
    private const int NonceSize = 12;
    private const int TagSize = 16;
    private readonly byte[] _key;

    public MfaSecretProtector(string keyBase64) : this(ParseKey(keyBase64)) { }

    public MfaSecretProtector(byte[] key)
    {
        if (key.Length != 32)
            throw new ArgumentException("MFA encryption key must be exactly 32 bytes.", nameof(key));
        _key = key.ToArray();
    }

    public static byte[] ParseKey(string? keyBase64)
    {
        if (string.IsNullOrWhiteSpace(keyBase64))
            throw new InvalidOperationException("Identity:MfaEncryptionKey is required.");
        try
        {
            var key = Convert.FromBase64String(keyBase64);
            if (key.Length != 32)
                throw new InvalidOperationException(
                    "Identity:MfaEncryptionKey must be base64 for exactly 32 bytes.");
            return key;
        }
        catch (FormatException)
        {
            throw new InvalidOperationException(
                "Identity:MfaEncryptionKey must be valid base64 for exactly 32 bytes.");
        }
    }

    public string Protect(string accountId, string secret)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(accountId);
        ArgumentException.ThrowIfNullOrWhiteSpace(secret);

        var plaintext = Encoding.UTF8.GetBytes(secret);
        var nonce = RandomNumberGenerator.GetBytes(NonceSize);
        var ciphertext = new byte[plaintext.Length];
        var tag = new byte[TagSize];

        using var aes = new AesGcm(_key, TagSize);
        aes.Encrypt(nonce, plaintext, ciphertext, tag, Encoding.UTF8.GetBytes(accountId));

        var combined = new byte[NonceSize + TagSize + ciphertext.Length];
        Buffer.BlockCopy(nonce, 0, combined, 0, NonceSize);
        Buffer.BlockCopy(tag, 0, combined, NonceSize, TagSize);
        Buffer.BlockCopy(ciphertext, 0, combined, NonceSize + TagSize, ciphertext.Length);
        return Convert.ToBase64String(combined);
    }

    public bool TryUnprotect(string accountId, string? protectedValue, out string secret)
    {
        secret = "";
        if (string.IsNullOrWhiteSpace(protectedValue)) return false;

        byte[] combined;
        try
        {
            combined = Convert.FromBase64String(protectedValue);
        }
        catch (FormatException)
        {
            return false;
        }
        if (combined.Length < NonceSize + TagSize + 1) return false;

        var nonce = combined.AsSpan(0, NonceSize);
        var tag = combined.AsSpan(NonceSize, TagSize);
        var ciphertext = combined.AsSpan(NonceSize + TagSize);
        var plaintext = new byte[ciphertext.Length];

        try
        {
            using var aes = new AesGcm(_key, TagSize);
            aes.Decrypt(nonce, ciphertext, tag, plaintext, Encoding.UTF8.GetBytes(accountId));
        }
        catch (CryptographicException)
        {
            return false;
        }

        secret = Encoding.UTF8.GetString(plaintext);
        return !string.IsNullOrWhiteSpace(secret);
    }
}
