using System.Diagnostics;
using System.Diagnostics.Metrics;
using Payment.Domain;

namespace Payment.Persistence;

public sealed record PaymentReconciliation(string OperationKey, string Outcome, PaymentCommandResult? Result);

public static class PaymentTelemetry
{
    public static readonly ActivitySource Source = new("RideHailing.Payment", "1.0.0");
    public static readonly Meter Meter = new("RideHailing.Payment", "1.0.0");
    public static readonly Counter<long> IdempotencyHits = Meter.CreateCounter<long>("payment_idempotency_hit_total");
    public static readonly Counter<long> Unknown = Meter.CreateCounter<long>("payment_unknown_total");
    public static readonly Counter<long> Reconciliations = Meter.CreateCounter<long>("payment_reconcile_total");
    public static readonly Counter<long> Outcomes = Meter.CreateCounter<long>("payment_provider_outcome_total");
    public static readonly Histogram<double> CommandDuration = Meter.CreateHistogram<double>("payment_command_duration_ms");
    public static readonly Counter<long> OutboxAttempts = Meter.CreateCounter<long>("payment_outbox_publish_total");
    public static readonly Histogram<double> OutboxDuration = Meter.CreateHistogram<double>("payment_outbox_publish_duration_ms");

    public static Activity? StartCommand(PaymentOperationType type, PaymentProviderMode mode)
    {
        var activity = Source.StartActivity("payment.command", ActivityKind.Internal);
        activity?.SetTag("payment.operation_type", type.ToString());
        activity?.SetTag("payment.provider.mode", mode.ToString());
        return activity;
    }

    public static void Complete(Activity? activity, PaymentCommandResult result, PaymentProviderMode mode,
        PaymentOperationType type, TimeSpan elapsed)
    {
        activity?.SetTag("payment.disposition", result.Disposition.ToString());
        activity?.SetTag("payment.state", result.State.ToString());
        activity?.SetTag("payment.provider.effect_occurred", result.ProviderEffectOccurred);
        if (result.ErrorCode is not null) activity?.SetTag("payment.error_code", result.ErrorCode);
        if (result.Disposition is PaymentCommandDisposition.Pending or PaymentCommandDisposition.Conflict)
            activity?.SetStatus(ActivityStatusCode.Error, result.ErrorCode ?? result.Disposition.ToString());
        CommandDuration.Record(elapsed.TotalMilliseconds,
            new KeyValuePair<string, object?>("payment.operation_type", type.ToString()),
            new KeyValuePair<string, object?>("payment.disposition", result.Disposition.ToString()));
        Record(result, mode, type);
    }

    public static void RecordOutbox(bool confirmed, TimeSpan elapsed)
    {
        var outcome = confirmed ? "confirmed" : "not-confirmed";
        OutboxAttempts.Add(1, new KeyValuePair<string, object?>("payment.outbox.outcome", outcome));
        OutboxDuration.Record(elapsed.TotalMilliseconds,
            new KeyValuePair<string, object?>("payment.outbox.outcome", outcome));
    }

    public static void Record(PaymentCommandResult result, PaymentProviderMode mode, PaymentOperationType? type = null)
    {
        var operationTags = type is { } operationType
            ? new[] { new KeyValuePair<string, object?>("payment.operation_type", operationType.ToString()) }
            : [];
        if (result.Disposition == PaymentCommandDisposition.ExistingResult)
        {
            IdempotencyHits.Add(1, operationTags);
            return;
        }
        // Conflicts and replay never invoked the simulated provider.
        if (result.Disposition == PaymentCommandDisposition.Conflict) return;
        if (result.ErrorCode is "PROVIDER_OUTCOME_UNKNOWN" or "PROVIDER_RESPONSE_LOST") Unknown.Add(1, operationTags);
        var tags = new List<KeyValuePair<string, object?>>
        {
            new("payment.provider.mode", mode.ToString()),
            new("payment.disposition", result.Disposition.ToString()),
            new("payment.state", result.State.ToString())
        };
        tags.AddRange(operationTags);
        Outcomes.Add(1, tags.ToArray());
    }
}
