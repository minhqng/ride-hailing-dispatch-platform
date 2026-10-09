using System.Diagnostics.Metrics;
using Payment.Domain;

namespace Payment.Persistence;

public sealed record PaymentReconciliation(string OperationKey, string Outcome, PaymentCommandResult? Result);

public static class PaymentTelemetry
{
    public static readonly Meter Meter = new("RideHailing.Payment", "1.0.0");
    public static readonly Counter<long> IdempotencyHits = Meter.CreateCounter<long>("payment_idempotency_hit_total");
    public static readonly Counter<long> Unknown = Meter.CreateCounter<long>("payment_unknown_total");
    public static readonly Counter<long> Reconciliations = Meter.CreateCounter<long>("payment_reconcile_total");
    public static readonly Counter<long> Outcomes = Meter.CreateCounter<long>("payment_provider_outcome_total");
    public static void Record(PaymentCommandResult result, PaymentProviderMode mode)
    {
        if (result.Disposition == PaymentCommandDisposition.ExistingResult)
        {
            IdempotencyHits.Add(1);
            return;
        }
        // Conflicts and replay never invoked the simulated provider.
        if (result.Disposition == PaymentCommandDisposition.Conflict) return;
        if (result.ErrorCode is "PROVIDER_OUTCOME_UNKNOWN" or "PROVIDER_RESPONSE_LOST") Unknown.Add(1);
        Outcomes.Add(1, new KeyValuePair<string, object?>("mode", mode.ToString()),
            new KeyValuePair<string, object?>("outcome", result.Disposition.ToString()));
    }
}
