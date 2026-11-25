using System.Diagnostics;
using System.Diagnostics.Metrics;

namespace Notification;

public static class NotificationTelemetry
{
    public static readonly ActivitySource Source = new("RideHailing.Notification", "1.0.0");
    public static readonly Meter Meter = new("RideHailing.Notification", "1.0.0");
    public static readonly Counter<long> Intake = Meter.CreateCounter<long>("notification_intake_total");
    public static readonly Counter<long> Deliveries = Meter.CreateCounter<long>("notification_delivery_total");
    public static readonly Histogram<double> DeliveryDuration = Meter.CreateHistogram<double>("notification_delivery_duration_ms");
    public static readonly Counter<long> FcmAttempts = Meter.CreateCounter<long>("notification_fcm_send_total");
    public static readonly Histogram<double> FcmDuration = Meter.CreateHistogram<double>("notification_fcm_send_duration_ms");

    public static void RecordIntake(string outcome) =>
        Intake.Add(1, new KeyValuePair<string, object?>("notification.intake.outcome", outcome));

    public static void RecordDelivery(string outcome, TimeSpan elapsed)
    {
        var tags = new[] { new KeyValuePair<string, object?>("notification.delivery.outcome", outcome) };
        Deliveries.Add(1, tags);
        DeliveryDuration.Record(elapsed.TotalMilliseconds, tags);
    }

    public static void RecordFcm(string outcome, TimeSpan elapsed)
    {
        var tags = new[] { new KeyValuePair<string, object?>("notification.fcm.outcome", outcome) };
        FcmAttempts.Add(1, tags);
        FcmDuration.Record(elapsed.TotalMilliseconds, tags);
    }
}
