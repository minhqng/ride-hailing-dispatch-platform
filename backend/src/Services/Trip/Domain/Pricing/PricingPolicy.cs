namespace Trip.Domain.Pricing;

public enum TaxInclusion
{
    Included,
    Excluded,
}

// Everything the pure engine needs besides route metrics and the requested
// promo. Surge is already resolved to basis points (1/100 of a percent) by the
// time-bucket policy; the engine caps it and never accepts a client value.
public sealed record PricingPolicy(
    PricingTable Table,
    int SurgeBps,
    int MaxSurgeBps,
    TaxInclusion TaxInclusion,
    decimal VatRate,
    decimal CommissionRate,
    long WaitingPerMinuteMinor,
    long CancellationFeeMinor)
{
    public void Validate()
    {
        Table.Validate();
        if (SurgeBps < 0) throw new ArgumentOutOfRangeException(nameof(SurgeBps));
        if (MaxSurgeBps is < 0 or > 10_000)
            throw new ArgumentOutOfRangeException(nameof(MaxSurgeBps),
                "Surge cap must be between 0 and 10000 basis points.");
        if (VatRate is < 0 or > 1) throw new ArgumentOutOfRangeException(nameof(VatRate));
        if (CommissionRate is < 0 or > 1)
            throw new ArgumentOutOfRangeException(nameof(CommissionRate));
        if (WaitingPerMinuteMinor < 0 || CancellationFeeMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(WaitingPerMinuteMinor));
    }
}
