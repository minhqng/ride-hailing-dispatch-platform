using System.Diagnostics;
using System.Diagnostics.Metrics;
using System.Net;
using System.Text;
using System.Text.Json;
using RideHailing.Security;

namespace Notification.Tests;

public sealed class FcmSenderTests
{
    private static NotificationSignal Signal() => new(Guid.NewGuid(), "private-account", "Trip", Guid.NewGuid().ToString("D"), "TripChanged");
    [Theory]
    [InlineData(200, "{}", SendOutcome.Delivered)]
    [InlineData(429, "{}", SendOutcome.Retryable)]
    [InlineData(503, "{}", SendOutcome.Retryable)]
    [InlineData(401, "{}", SendOutcome.Retryable)]
    [InlineData(400, "{}", SendOutcome.PermanentFailure)]
    [InlineData(404, "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"UNREGISTERED\"}]}}", SendOutcome.InvalidToken)]
    public async Task Uses_v1_data_only_payload_and_classifies_errors(int status, string body, SendOutcome expected)
    {
        var handler = new HttpFake(status, body);
        var sender = new FcmSender(new HttpClient(handler), "test-project", _ => Task.FromResult("short-lived-test-token"));
        Assert.Equal(expected, await sender.SendAsync("device-token", Signal(), default));
        using var payload = JsonDocument.Parse(handler.Body!);
        var message = payload.RootElement.GetProperty("message");
        Assert.False(message.TryGetProperty("notification", out _));
        var keys = message.GetProperty("data").EnumerateObject().Select(x => x.Name).Order().ToArray();
        Assert.Equal(new[] { "eventType", "notificationId", "resourceId", "resourceType" }, keys);
        Assert.DoesNotContain("private-account", handler.Body!);
    }
    [Fact]
    public async Task Reads_rotated_access_token_for_each_send()
    {
        var handler = new HttpFake(200, "{}"); var tokens = 0;
        var sender = new FcmSender(new HttpClient(handler), "test-project", _ => Task.FromResult("token-" + ++tokens));
        await sender.SendAsync("device", Signal(), default); await sender.SendAsync("device", Signal(), default);
        Assert.Equal(new[] { "token-1", "token-2" }, handler.Tokens);
    }
    [Fact]
    public async Task Credential_read_failure_retries_without_sending_and_can_recover()
    {
        var handler = new HttpFake(200, "{}");
        var reads = 0;
        var sender = new FcmSender(new HttpClient(handler), "test-project", _ =>
            ++reads == 1
                ? Task.FromException<string>(new IOException("Credential source temporarily unavailable."))
                : Task.FromResult("rotated-test-token"));

        Assert.Equal(SendOutcome.Retryable, await sender.SendAsync("device", Signal(), default));
        Assert.Empty(handler.Tokens);
        Assert.Equal(SendOutcome.Delivered, await sender.SendAsync("device", Signal(), default));
        Assert.Equal(new[] { "rotated-test-token" }, handler.Tokens);
    }

    [Fact]
    public async Task Caller_cancellation_during_credential_read_is_propagated()
    {
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        var handler = new HttpFake(200, "{}");
        var sender = new FcmSender(new HttpClient(handler), "test-project",
            ct => Task.FromCanceled<string>(ct));

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            sender.SendAsync("device", Signal(), cancellation.Token));
        Assert.Empty(handler.Tokens);
    }

    [Theory]
    [InlineData("{\"paymentSuccess\":true}")]
    [InlineData("{\"pickupPin\":\"482913\"}")]
    [InlineData("{\"clearPin\":\"482913\"}")]
    [InlineData("{\"pin\":\"482913\"}")]
    public void Extra_business_or_pin_fields_are_rejected(string json) {
        Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<NotificationSignal>(json));
    }

    [Fact]
    public async Task Fcm_payload_contains_no_clear_pin_and_rejects_a_pin_field()
    {
        var handler = new HttpFake(200, "{}");
        var sender = new FcmSender(new HttpClient(handler), "test-project", _ => Task.FromResult("test-token"));
        Assert.Equal(SendOutcome.Delivered, await sender.SendAsync("device-token", Signal(), default));

        using (var payload = JsonDocument.Parse(handler.Body!))
        {
            var data = payload.RootElement.GetProperty("message").GetProperty("data");
            foreach (var property in data.EnumerateObject())
            {
                Assert.False(PickupPinPrivacy.IsSecretFieldName(property.Name));
                Assert.DoesNotContain("4821", property.Value.GetString());
            }
        }

        var invalid = $$"""
            {"notificationId":"{{Guid.NewGuid()}}","accountId":"rider","resourceType":"Trip",
             "resourceId":"{{Guid.NewGuid()}}","eventType":"TripChanged","pickupPin":"4821"}
            """;
        Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<NotificationSignal>(invalid));
    }
    [Fact]
    public async Task Fcm_send_emits_span_and_metric_without_token_or_account_identity()
    {
        Activity? captured = null;
        using var activityListener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == "RideHailing.Notification",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity => captured = activity
        };
        ActivitySource.AddActivityListener(activityListener);
        var outcomes = new List<string?>();
        using var meterListener = new MeterListener
        {
            InstrumentPublished = (instrument, owner) =>
            {
                if (instrument.Name == "notification_fcm_send_total") owner.EnableMeasurementEvents(instrument);
            }
        };
        meterListener.SetMeasurementEventCallback<long>((_, _, tags, _) =>
        {
            foreach (var tag in tags)
                if (tag.Key == "notification.fcm.outcome")
                    outcomes.Add(tag.Value?.ToString());
        });
        meterListener.Start();

        var handler = new HttpFake(200, "{}");
        var sender = new FcmSender(new HttpClient(handler), "test-project", _ => Task.FromResult("test-token"));
        Assert.Equal(SendOutcome.Delivered, await sender.SendAsync("device-token", Signal(), default));

        Assert.NotNull(captured);
        Assert.Equal("notification.fcm.send", captured!.DisplayName);
        var tags = captured.TagObjects.ToDictionary(tag => tag.Key, tag => tag.Value?.ToString());
        Assert.Equal("TripChanged", tags["notification.event_type"]);
        Assert.Equal("Trip", tags["notification.resource_type"]);
        Assert.Equal("Delivered", tags["notification.fcm.outcome"]);
        Assert.DoesNotContain(tags.Keys, key => key.Contains("token", StringComparison.OrdinalIgnoreCase));
        Assert.DoesNotContain(tags.Keys, key => key.Contains("account", StringComparison.OrdinalIgnoreCase));
        Assert.Contains("Delivered", outcomes);
    }

    private sealed class HttpFake(int status, string body) : HttpMessageHandler {
        public string? Body; public List<string?> Tokens = [];
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) {
            Assert.Equal("https://fcm.googleapis.com/v1/projects/test-project/messages:send", request.RequestUri!.ToString());
            Body = await request.Content!.ReadAsStringAsync(ct); Tokens.Add(request.Headers.Authorization?.Parameter);
            return new((HttpStatusCode)status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
        }
    }
}
