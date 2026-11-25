using System.Diagnostics;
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
            foreach (var tag in tags) Assert.Contains(tag.Key, new[]
            {
                "payment.provider.mode", "payment.disposition", "payment.state", "payment.operation_type"
            });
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

    [Fact]
    public void In_memory_payment_command_emits_business_span_with_safe_tags()
    {
        Activity? captured = null;
        using var listener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == "RideHailing.Payment",
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity => captured = activity
        };
        ActivitySource.AddActivityListener(listener);

        var result = new PaymentDatabase().Execute("trace-key", Guid.NewGuid(), PaymentOperationType.Authorize,
            1000, "USD", PaymentProviderMode.Success, DateTimeOffset.UtcNow);

        Assert.NotNull(captured);
        Assert.Equal("payment.command", captured!.DisplayName);
        var tags = captured.TagObjects.ToDictionary(tag => tag.Key, tag => tag.Value);
        Assert.Equal("Authorize", tags["payment.operation_type"]);
        Assert.Equal("Success", tags["payment.provider.mode"]);
        Assert.Equal(result.Disposition.ToString(), tags["payment.disposition"]);
        Assert.Equal(result.State.ToString(), tags["payment.state"]);
        Assert.DoesNotContain(tags.Keys, key => key.Contains("pin", StringComparison.OrdinalIgnoreCase));
        Assert.DoesNotContain(tags.Keys, key => key.Contains("token", StringComparison.OrdinalIgnoreCase));
    }
}
