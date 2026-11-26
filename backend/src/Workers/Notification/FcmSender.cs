using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

namespace Notification;

public sealed class FcmSender : INotificationSender
{
    private readonly HttpClient _client;
    private readonly string _projectId;
    private readonly IFcmAccessTokenProvider _accessToken;

    public FcmSender(HttpClient client, string projectId, IFcmAccessTokenProvider accessToken)
    {
        _client = client;
        _projectId = projectId;
        _accessToken = accessToken;
    }

    // Compatibility seam for existing callers/tests that already supply a
    // delegate; production selects a credential provider in Program.cs.
    public FcmSender(HttpClient client, string projectId, Func<CancellationToken, Task<string>> accessToken)
        : this(client, projectId, new DelegateAccessTokenProvider(accessToken)) { }

    public async Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct)
    {
        signal.Validate();
        if (string.IsNullOrWhiteSpace(_projectId) || _projectId.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-'))
            throw new InvalidOperationException("Invalid FCM project id.");
        using var request = new HttpRequestMessage(HttpMethod.Post,
            $"https://fcm.googleapis.com/v1/projects/{_projectId}/messages:send");
        request.Content = JsonContent.Create(new { message = new { token, data = signal.Data() } });
        using var span = NotificationTelemetry.Source.StartActivity("notification.fcm.send", ActivityKind.Producer);
        span?.SetTag("notification.event_type", signal.EventType);
        span?.SetTag("notification.resource_type", signal.ResourceType);
        var started = Stopwatch.GetTimestamp();
        var outcome = "exception";
        try
        {
            var accessToken = (await _accessToken.GetAccessTokenAsync(ct)).Trim();
            if (accessToken.Length == 0)
                throw new FcmCredentialException("FCM access token is empty.");
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", accessToken);
            using var response = await _client.SendAsync(request, ct);
            if (response.IsSuccessStatusCode) { outcome = SendOutcome.Delivered.ToString(); return SendOutcome.Delivered; }
            if (response.StatusCode == HttpStatusCode.TooManyRequests || (int)response.StatusCode >= 500 ||
                response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden)
            {
                outcome = SendOutcome.Retryable.ToString();
                return SendOutcome.Retryable;
            }
            // INVALID_ARGUMENT may describe a bad payload; it is not proof a token is invalid.
            try {
                using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync(ct));
                if (body.RootElement.TryGetProperty("error", out var error) && error.TryGetProperty("details", out var details) &&
                    details.ValueKind == JsonValueKind.Array && details.EnumerateArray().Any(d =>
                        d.TryGetProperty("@type", out var type) && type.GetString() == "type.googleapis.com/google.firebase.fcm.v1.FcmError" &&
                        d.TryGetProperty("errorCode", out var code) && code.GetString() == "UNREGISTERED"))
                {
                    outcome = SendOutcome.InvalidToken.ToString();
                    return SendOutcome.InvalidToken;
                }
            } catch (JsonException) { }
            outcome = SendOutcome.PermanentFailure.ToString();
            return SendOutcome.PermanentFailure;
        }
        // Missing/rotating credentials are configuration, not a send failure:
        // keep the durable job on its bounded retry path and never send without
        // an Authorization header.
        catch (FcmCredentialException) { outcome = SendOutcome.Retryable.ToString(); return SendOutcome.Retryable; }
        // Credential mounts can be temporarily unavailable during rotation.
        // Keep the durable job on its bounded retry path instead of stopping intake.
        catch (IOException) { outcome = SendOutcome.Retryable.ToString(); return SendOutcome.Retryable; }
        catch (HttpRequestException) { outcome = SendOutcome.Retryable.ToString(); return SendOutcome.Retryable; }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            outcome = SendOutcome.Retryable.ToString();
            return SendOutcome.Retryable;
        }
        finally
        {
            span?.SetTag("notification.fcm.outcome", outcome);
            NotificationTelemetry.RecordFcm(outcome, Stopwatch.GetElapsedTime(started));
        }
    }

    private sealed class DelegateAccessTokenProvider(Func<CancellationToken, Task<string>> accessToken)
        : IFcmAccessTokenProvider
    {
        public Task<string> GetAccessTokenAsync(CancellationToken ct) => accessToken(ct);
    }
}
