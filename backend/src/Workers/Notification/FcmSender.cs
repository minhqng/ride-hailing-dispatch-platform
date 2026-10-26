using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

namespace Notification;

public sealed class FcmSender(HttpClient client, string projectId,
    Func<CancellationToken, Task<string>> accessToken) : INotificationSender
{
    public async Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct)
    {
        signal.Validate();
        if (string.IsNullOrWhiteSpace(projectId) || projectId.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-'))
            throw new InvalidOperationException("Invalid FCM project id.");
        using var request = new HttpRequestMessage(HttpMethod.Post,
            $"https://fcm.googleapis.com/v1/projects/{projectId}/messages:send");
        request.Content = JsonContent.Create(new { message = new { token, data = signal.Data() } });
        try
        {
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", (await accessToken(ct)).Trim());
            using var response = await client.SendAsync(request, ct);
            if (response.IsSuccessStatusCode) return SendOutcome.Delivered;
            if (response.StatusCode == HttpStatusCode.TooManyRequests || (int)response.StatusCode >= 500 ||
                response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden)
                return SendOutcome.Retryable;
            // INVALID_ARGUMENT may describe a bad payload; it is not proof a token is invalid.
            try {
                using var body = JsonDocument.Parse(await response.Content.ReadAsStringAsync(ct));
                if (body.RootElement.TryGetProperty("error", out var error) && error.TryGetProperty("details", out var details) &&
                    details.ValueKind == JsonValueKind.Array && details.EnumerateArray().Any(d =>
                        d.TryGetProperty("@type", out var type) && type.GetString() == "type.googleapis.com/google.firebase.fcm.v1.FcmError" &&
                        d.TryGetProperty("errorCode", out var code) && code.GetString() == "UNREGISTERED"))
                    return SendOutcome.InvalidToken;
            } catch (JsonException) { }
            return SendOutcome.PermanentFailure;
        }
        // Credential mounts can be temporarily unavailable during rotation.
        // Keep the durable job on its bounded retry path instead of stopping intake.
        catch (IOException) { return SendOutcome.Retryable; }
        catch (HttpRequestException) { return SendOutcome.Retryable; }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { return SendOutcome.Retryable; }
    }
}
