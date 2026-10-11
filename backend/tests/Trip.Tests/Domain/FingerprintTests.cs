using Trip.Application;
using Xunit;

namespace Trip.Tests.Domain;

// Pure unit proofs for logical request identity (no DB, no web).
public sealed class FingerprintTests
{
    [Fact]
    public void Compute_SameParsedValues_DifferentSpelling_SameFingerprint()
    {
        // 21 vs 21.0 vs 21.000 parse to the same double; canonicalization
        // must not conflict merely because serialization differed.
        var a = CreateRideFingerprint.Compute(21, 106.5, 10.8, 106.7);
        var b = CreateRideFingerprint.Compute(21.0, 106.50, 10.80, 106.700);

        Assert.Equal(a, b);
        Assert.Equal(64, a.Length);
    }

    [Fact]
    public void Compute_ChangedPickup_Conflicts()
    {
        var a = CreateRideFingerprint.Compute(10.772, 106.698, 10.818, 106.652);
        var b = CreateRideFingerprint.Compute(10.773, 106.698, 10.818, 106.652);

        Assert.NotEqual(a, b);
    }

    [Fact]
    public void Compute_ChangedDropoff_Conflicts()
    {
        var a = CreateRideFingerprint.Compute(10.772, 106.698, 10.818, 106.652);
        var b = CreateRideFingerprint.Compute(10.772, 106.698, 10.819, 106.652);

        Assert.NotEqual(a, b);
    }

    [Fact]
    public void Compute_SwappedEndpoints_Conflicts()
    {
        var a = CreateRideFingerprint.Compute(10.772, 106.698, 10.818, 106.652);
        var b = CreateRideFingerprint.Compute(10.818, 106.652, 10.772, 106.698);

        Assert.NotEqual(a, b);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("   ")]
    public void IdempotencyKey_MissingOrBlank_IsInvalid(string? key)
    {
        Assert.False(IdempotencyKeyValidator.TryValidate(key, out _, out var error));
        Assert.False(string.IsNullOrWhiteSpace(error));
    }

    [Fact]
    public void IdempotencyKey_TooLong_IsInvalid()
    {
        var key = new string('k', 129);
        Assert.False(IdempotencyKeyValidator.TryValidate(key, out _, out _));
    }

    [Fact]
    public void IdempotencyKey_UuidShape_IsValid()
    {
        Assert.True(IdempotencyKeyValidator.TryValidate(
            "550e8400-e29b-41d4-a716-446655440000", out var normalized, out _));
        Assert.Equal("550e8400-e29b-41d4-a716-446655440000", normalized);
    }

    [Fact]
    public void IdempotencyKey_OpaqueToken_IsValid()
    {
        Assert.True(IdempotencyKeyValidator.TryValidate("ride_ABC-123.xyz:7", out var normalized, out _));
        Assert.Equal("ride_ABC-123.xyz:7", normalized);
    }
}
