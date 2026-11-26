namespace Notification;

/// <summary>
/// Supplies the bearer token for FCM HTTP v1. Implementations must fail closed
/// when credentials are missing or invalid; credential values never belong in
/// exception messages, logs, delivery records or responses.
/// </summary>
public interface IFcmAccessTokenProvider
{
    Task<string> GetAccessTokenAsync(CancellationToken ct);
}

/// <summary>
/// A configured credential source could not produce a token. Treated as a
/// retryable delivery failure so the durable job keeps its bounded retry path
/// while a secret mount is corrected or rotated.
/// </summary>
public sealed class FcmCredentialException(string message, Exception? innerException = null)
    : Exception(message, innerException);

/// <summary>
/// Existing deployment contract: a short-lived OAuth token is written to a
/// secret file and rotated atomically. Read on every send so rotation is
/// visible without a restart.
/// </summary>
public sealed class AccessTokenFileFcmAccessTokenProvider(string path) : IFcmAccessTokenProvider
{
    public async Task<string> GetAccessTokenAsync(CancellationToken ct)
    {
        try
        {
            var token = (await File.ReadAllTextAsync(path, ct)).Trim();
            if (token.Length == 0)
                throw new FcmCredentialException("FCM access token file is empty.");
            return token;
        }
        catch (FcmCredentialException) { throw; }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
        {
            throw new FcmCredentialException("FCM access token file is unavailable.", ex);
        }
    }
}
