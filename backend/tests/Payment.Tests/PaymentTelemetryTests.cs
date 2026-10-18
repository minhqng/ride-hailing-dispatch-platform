using System.Diagnostics.Metrics;
using Payment.Domain;
using Payment.Persistence;

namespace Payment.Tests;

[CollectionDefinition("Payment metrics", DisableParallelization = true)]
public sealed class PaymentMetricsCollection { }

[Collection("Payment metrics")]
public sealed class PaymentTelemetryTests
{
    [Fact]
    public void Replay_and_conflict_do_not_count_as_provider_attempts_or_new_unknowns()
    {
        var counts = new Dictionary<string, long>();
        using var listener = new MeterListener();
        listener.InstrumentPublished = (instrument, owner) => {
            if (instrument.Meter.Name == "RideHailing.Payment") owner.EnableMeasurementEvents(instrument);
        };
        listener.SetMeasurementEventCallback<long>((instrument, value, tags, _) => {
            counts[instrument.Name] = counts.GetValueOrDefault(instrument.Name) + value;
            foreach (var tag in tags) Assert.Contains(tag.Key, new[] { "mode", "outcome" });
        });
        listener.Start();
        var result = new PaymentCommandResult(PaymentCommandDisposition.Pending, PaymentOperationState.Authorizing,
            Guid.NewGuid(), false, null, "PROVIDER_OUTCOME_UNKNOWN");
        PaymentTelemetry.Record(result, PaymentProviderMode.TimeoutBeforeEffect);
        PaymentTelemetry.Record(result with { Disposition = PaymentCommandDisposition.ExistingResult }, PaymentProviderMode.Success);
        PaymentTelemetry.Record(result with { Disposition = PaymentCommandDisposition.Conflict }, PaymentProviderMode.Success);
        Assert.Equal(1, counts["payment_provider_outcome_total"]);
        Assert.Equal(1, counts["payment_unknown_total"]);
        Assert.Equal(1, counts["payment_idempotency_hit_total"]);
    }
}
