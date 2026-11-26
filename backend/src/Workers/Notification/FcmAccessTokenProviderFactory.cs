using Microsoft.Extensions.Configuration;

namespace Notification;

/// <summary>
/// Chooses the credential source once at startup. Service-account minting wins
/// when configured; the externally rotated access-token file remains the
/// fallback. Missing credentials fail configuration instead of sending
/// unauthenticated requests.
/// </summary>
public static class FcmAccessTokenProviderFactory
{
    public static IFcmAccessTokenProvider Create(
        IConfiguration configuration,
        HttpClient client,
        TimeProvider? clock = null,
        Func<string, string?>? environment = null)
    {
        environment ??= Environment.GetEnvironmentVariable;

        var serviceAccountFile = FirstNonBlank(
            configuration["Fcm:ServiceAccountFile"],
            environment("FCM_SERVICE_ACCOUNT_FILE"));
        if (serviceAccountFile is not null)
            return new ServiceAccountFcmAccessTokenProvider(client, serviceAccountFile, clock);

        var accessTokenFile = FirstNonBlank(
            configuration["Fcm:AccessTokenFile"],
            environment("FCM_ACCESS_TOKEN_FILE"));
        if (accessTokenFile is not null)
            return new AccessTokenFileFcmAccessTokenProvider(accessTokenFile);

        throw new InvalidOperationException(
            "FCM credentials are required: set Fcm:ServiceAccountFile " +
            "(FCM_SERVICE_ACCOUNT_FILE) or Fcm:AccessTokenFile.");
    }

    private static string? FirstNonBlank(params string?[] values) =>
        values.FirstOrDefault(value => !string.IsNullOrWhiteSpace(value))?.Trim();
}
