using Microsoft.Extensions.Configuration;

namespace Identity.Tests;

/// <summary>
/// The production slice must fail startup when enabled without externally
/// supplied issuer/audience/signing/admin/MFA configuration. These checks are
/// configuration-only and need no database or container.
/// </summary>
public sealed class IdentityProductionOptionsTests
{
    [Fact]
    public void FromConfiguration_WithoutRequiredSecrets_Throws()
    {
        var configuration = new ConfigurationBuilder().Build();

        var error = Assert.Throws<InvalidOperationException>(
            () => IdentityProductionOptions.FromConfiguration(configuration));

        Assert.Contains("Authentication:Issuer", error.Message);
    }

    [Fact]
    public void FromConfiguration_WithOnlyTokenSettings_StillRequiresAdminAndMfaKeys()
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Authentication:Issuer"] = "issuer",
                ["Authentication:Audience"] = "audience",
                ["Authentication:SigningKey"] = "at-least-32-bytes-of-signing-key-material"
            })
            .Build();

        var error = Assert.Throws<InvalidOperationException>(
            () => IdentityProductionOptions.FromConfiguration(configuration));

        Assert.Contains("AdminKey", error.Message);
    }
}
