using System.Diagnostics;
using System.Diagnostics.Metrics;
using Dapper;
using Npgsql;
using RideHailing.Messaging;
using Testcontainers.PostgreSql;

namespace Notification.Tests;

[CollectionDefinition("Notification telemetry", DisableParallelization = true)]
public sealed class NotificationTelemetryCollection { }

[Collection("Notification telemetry")]
public sealed class NotificationTelemetryTests : IAsyncLifetime
{
    private readonly PostgreSqlContainer postgres = new PostgreSqlBuilder("postgres:18.6").Build();
    private NpgsqlDataSource source = null!;
    private NotificationPipeline pipeline = null!;
    public async Task InitializeAsync()
    {
        await postgres.StartAsync();
        source = NpgsqlDataSource.Create(postgres.GetConnectionString());
        await using var command = source.CreateCommand(await File.ReadAllTextAsync(
            Path.Combine(AppContext.BaseDirectory, "notification-schema.sql")));
        await command.ExecuteNonQueryAsync();
        pipeline = new(source);
    }
    public async Task DisposeAsync() { await source.DisposeAsync(); await postgres.DisposeAsync(); }

    [Fact]
    public async Task Intake_and_delivery_emit_spans_and_outcome_metrics_without_account_or_token()
    {
        var activities = new List<Activity>();
        using var activityListener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == "RideHailing.Notification",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity => { lock (activities) activities.Add(activity); }
        };
        ActivitySource.AddActivityListener(activityListener);

        var counts = new Dictionary<string, long>();
        var tagValues = new Dictionary<string, List<string>>();
        using var meterListener = new MeterListener
        {
            InstrumentPublished = (instrument, owner) =>
            {
                if (instrument.Meter.Name == "RideHailing.Notification") owner.EnableMeasurementEvents(instrument);
            }
        };
        meterListener.SetMeasurementEventCallback<long>((instrument, value, tags, _) =>
        {
            lock (counts) counts[instrument.Name] = counts.GetValueOrDefault(instrument.Name) + value;
            foreach (var tag in tags)
            {
                if (!tag.Key.Contains("outcome", StringComparison.Ordinal)) continue;
                lock (tagValues)
                {
                    if (!tagValues.TryGetValue(instrument.Name, out var values))
                        tagValues[instrument.Name] = values = [];
                    values.Add(tag.Value?.ToString() ?? "");
                }
            }
        });
        meterListener.Start();

        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "device-token", default);
        var id = Guid.NewGuid();
        var trip = Guid.NewGuid().ToString("D");
        var message = new MessageEnvelopeV1<NotificationSignal>(id, "NotificationRequested", 1,
            DateTimeOffset.UtcNow, "flow", null, trip, 1, new(id, "rider", "Trip", trip, "TripChanged"));
        await pipeline.EnqueueAsync(message, default);
        await pipeline.EnqueueAsync(message, default);
        Assert.True(await pipeline.DeliverOneAsync(new Sender(), default));

        Assert.Equal(2, counts["notification_intake_total"]);
        Assert.Equal(1, counts["notification_delivery_total"]);
        Assert.Contains("accepted", tagValues["notification_intake_total"]);
        Assert.Contains("duplicate", tagValues["notification_intake_total"]);
        Assert.Contains("Delivered", tagValues["notification_delivery_total"]);

        var notifications = activities.Where(activity => activity.Source.Name == "RideHailing.Notification").ToArray();
        Assert.Contains(notifications, activity => activity.DisplayName == "notification.intake");
        var delivery = Assert.Single(notifications, activity => activity.DisplayName == "notification.deliver");
        Assert.Equal("TripChanged", delivery.GetTagItem("notification.event_type"));
        Assert.Equal("Trip", delivery.GetTagItem("notification.resource_type"));
        Assert.Equal("Delivered", delivery.GetTagItem("notification.delivery.outcome"));
        Assert.DoesNotContain(notifications.SelectMany(activity => activity.TagObjects),
            tag => tag.Key.Contains("token", StringComparison.OrdinalIgnoreCase) ||
                   tag.Key.Contains("account", StringComparison.OrdinalIgnoreCase));
        Assert.DoesNotContain(notifications.SelectMany(activity => activity.TagObjects),
            tag => (tag.Value?.ToString() ?? "").Contains("device-token", StringComparison.Ordinal));
    }

    private sealed class Sender : INotificationSender
    {
        public Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct) =>
            Task.FromResult(SendOutcome.Delivered);
    }
}
