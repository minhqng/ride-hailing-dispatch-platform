using System.Security.Cryptography;
using System.Text;

namespace Identity;

/// <summary>
/// RFC 6238 TOTP, SHA-1, 30-second step, 6 digits, +/-1 step verification
/// window. SHA-1 is the interoperable authenticator default and is used only
/// as the HMAC in TOTP, never for password hashing.
/// </summary>
public static class Totp
{
    public const int Digits = 6;
    public const int PeriodSeconds = 30;
    public const int DefaultSecretBytes = 20;
    private const string Base32Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    public static string GenerateSecret(int byteLength = DefaultSecretBytes)
    {
        if (byteLength is < 16 or > 64)
            throw new ArgumentOutOfRangeException(nameof(byteLength), "TOTP secret must be 16..64 bytes.");
        return Base32Encode(RandomNumberGenerator.GetBytes(byteLength));
    }

    public static string ComputeCode(string secretBase32, DateTimeOffset timestamp)
    {
        var secret = Base32Decode(secretBase32);
        var step = timestamp.ToUnixTimeSeconds() / PeriodSeconds;
        var counter = BitConverter.GetBytes(step);
        if (BitConverter.IsLittleEndian) Array.Reverse(counter);

        using var hmac = new HMACSHA1(secret);
        var digest = hmac.ComputeHash(counter);
        var offset = digest[^1] & 0x0f;
        var binary = ((digest[offset] & 0x7f) << 24) |
                     ((digest[offset + 1] & 0xff) << 16) |
                     ((digest[offset + 2] & 0xff) << 8) |
                     (digest[offset + 3] & 0xff);
        var code = binary % 1_000_000;
        return code.ToString("D6", System.Globalization.CultureInfo.InvariantCulture);
    }

    public static bool Verify(string secretBase32, string? code, DateTimeOffset now, int windowSteps = 1)
    {
        if (code is null || code.Length != Digits || !code.All(char.IsAsciiDigit)) return false;
        if (windowSteps is < 0 or > 2)
            throw new ArgumentOutOfRangeException(nameof(windowSteps));

        for (var offset = -windowSteps; offset <= windowSteps; offset++)
        {
            var candidate = ComputeCode(secretBase32,
                now.AddSeconds(offset * (double)PeriodSeconds));
            if (CryptographicOperations.FixedTimeEquals(
                    Encoding.ASCII.GetBytes(candidate), Encoding.ASCII.GetBytes(code)))
                return true;
        }
        return false;
    }

    public static string BuildOtpAuthUri(string issuer, string accountId, string secretBase32)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(issuer);
        ArgumentException.ThrowIfNullOrWhiteSpace(accountId);
        var label = Uri.EscapeDataString(issuer) + ":" + Uri.EscapeDataString(accountId);
        return $"otpauth://totp/{label}?secret={Uri.EscapeDataString(secretBase32)}" +
               $"&issuer={Uri.EscapeDataString(issuer)}&algorithm=SHA1&digits={Digits}&period={PeriodSeconds}";
    }

    private static string Base32Encode(byte[] data)
    {
        var output = new StringBuilder((data.Length * 8 + 4) / 5);
        var buffer = 0;
        var bits = 0;
        foreach (var value in data)
        {
            buffer = (buffer << 8) | value;
            bits += 8;
            while (bits >= 5)
            {
                output.Append(Base32Alphabet[(buffer >> (bits - 5)) & 0x1f]);
                bits -= 5;
            }
        }
        if (bits > 0) output.Append(Base32Alphabet[(buffer << (5 - bits)) & 0x1f]);
        return output.ToString();
    }

    private static byte[] Base32Decode(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
            throw new ArgumentException("TOTP secret is empty.", nameof(value));

        var cleaned = value.Trim().TrimEnd('=').Replace(" ", "", StringComparison.Ordinal)
            .ToUpperInvariant();
        var output = new List<byte>(cleaned.Length * 5 / 8);
        var buffer = 0;
        var bits = 0;
        foreach (var character in cleaned)
        {
            var index = Base32Alphabet.IndexOf(character);
            if (index < 0) throw new FormatException("TOTP secret is not valid base32.");
            buffer = (buffer << 5) | index;
            bits += 5;
            if (bits >= 8)
            {
                output.Add((byte)((buffer >> (bits - 8)) & 0xff));
                bits -= 8;
            }
        }
        return output.ToArray();
    }
}
