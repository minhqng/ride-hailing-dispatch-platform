using System.Text.Json;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// POST /quotes: authenticated Rider, fare preview. It accepts the same
// pickup/dropoff JSON shape as POST /rides, plus optional serviceTier and
// paymentMethod, but never creates a Trip. The returned quote is advisory:
// CreateRide remains the authority, re-validates the points, re-prices and
// freezes its own FareSnapshot. When a database is configured, quoteId is
// recorded in trip_quotes so CreateRide can optionally validate it; without a
// database the preview still works and the quote is simply not redeemable.
//
// The body is parsed explicitly (rather than model-bound) so missing fields,
// malformed JSON and non-finite/overflowing numbers all return the stable
// error envelope instead of a framework-generated 400.
public static class RideQuoteEndpoints
{
    public static void MapRideQuoteEndpoints(this WebApplication app)
    {
        app.MapPost("/quotes", HandleQuoteAsync).RequireAuthorization("Rider");
    }

    public sealed record RideQuoteDto(
        Guid QuoteId,
        FareDto Fare,
        double DistanceKm,
        int EtaMinutes,
        DateTime ExpiresAt,
        string QuoteVersion)
    {
        public static RideQuoteDto FromDomain(RideQuote quote) => new(
            quote.QuoteId,
            new FareDto(
                quote.Fare.AmountMinor,
                quote.Fare.Currency,
                quote.Fare.PriceVersion,
                quote.Fare.FrozenAt),
            quote.DistanceKm,
            quote.EtaMinutes,
            quote.ExpiresAt,
            quote.QuoteVersion);
    }

    private static async Task<IResult> HandleQuoteAsync(
        HttpContext http, TripDbContext db, CancellationToken ct)
    {
        JsonDocument document;
        try
        {
            document = await JsonDocument.ParseAsync(http.Request.Body, cancellationToken: ct)
                .ConfigureAwait(false);
        }
        catch (JsonException)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed,
                "The request body must be valid JSON.");
        }

        using (document)
        {
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object ||
                !root.TryGetProperty("pickup", out var pickup) ||
                !root.TryGetProperty("dropoff", out var dropoff) ||
                pickup.ValueKind != JsonValueKind.Object ||
                dropoff.ValueKind != JsonValueKind.Object)
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    "Pickup and dropoff are required.");
            }

            if (!TryReadCoordinate(pickup, "latitude", out var pickupLatitude, out var coordinateError) ||
                !TryReadCoordinate(pickup, "longitude", out var pickupLongitude, out coordinateError) ||
                !TryReadCoordinate(dropoff, "latitude", out var dropoffLatitude, out coordinateError) ||
                !TryReadCoordinate(dropoff, "longitude", out var dropoffLongitude, out coordinateError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    coordinateError ?? "The request is invalid.");
            }

            if (!TryReadOptionalString(root, "serviceTier", out var serviceTier, out var fieldError) ||
                !TryReadOptionalString(root, "paymentMethod", out var paymentMethod, out fieldError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    fieldError ?? "The request is invalid.");
            }

            if (!RideQuotePolicy.TryCreate(
                    pickupLatitude, pickupLongitude,
                    dropoffLatitude, dropoffLongitude,
                    DateTime.UtcNow, serviceTier, paymentMethod,
                    out var quote,
                    out var validationError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    validationError ?? "The request is invalid.");
            }

            // Best-effort redemption record. The quote contract remains
            // advisory and works without a Trip database; when a database is
            // configured, CreateRide can later validate the optional quoteId.
            if (RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            {
                await TryPersistQuoteAsync(db, riderId, quote,
                    pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude, ct)
                    .ConfigureAwait(false);
            }

            return Results.Ok(RideQuoteDto.FromDomain(quote));
        }
    }

    private static async Task TryPersistQuoteAsync(
        TripDbContext db, string riderId, RideQuote quote,
        double pickupLatitude, double pickupLongitude,
        double dropoffLatitude, double dropoffLongitude,
        CancellationToken ct)
    {
        try
        {
            db.Quotes.Add(TripQuote.Create(
                quote.QuoteId, riderId,
                pickupLatitude, pickupLongitude, dropoffLatitude, dropoffLongitude,
                quote.ServiceTier, quote.PaymentMethod,
                quote.Fare.AmountMinor, quote.Fare.Currency, quote.Fare.PriceVersion,
                quote.DistanceKm, quote.EtaMinutes, quote.Fare.FrozenAt, quote.ExpiresAt));
            await db.SaveChangesAsync(ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            // Advisory only: a missing/unavailable database must not turn a
            // read-only preview into a failed quote. Redemption simply cannot
            // be offered for this quoteId.
        }
    }

    private static bool TryReadOptionalString(
        JsonElement root, string name, out string? value, out string? error)
    {
        value = null;
        error = null;
        if (!root.TryGetProperty(name, out var element) || element.ValueKind == JsonValueKind.Null)
        {
            return true;
        }

        if (element.ValueKind != JsonValueKind.String)
        {
            error = $"{name} must be a string.";
            return false;
        }

        value = element.GetString();
        return true;
    }

    private static bool TryReadCoordinate(
        JsonElement point, string name, out double value, out string? error)
    {
        value = 0;
        error = null;

        if (!point.TryGetProperty(name, out var element))
        {
            error = "Pickup and dropoff latitude/longitude are required.";
            return false;
        }

        // TryGetDouble rejects 1e400/overflow. The finite check keeps any
        // representation the parser might accept out of the domain layer.
        if (element.ValueKind != JsonValueKind.Number ||
            !element.TryGetDouble(out value) ||
            !double.IsFinite(value))
        {
            error = "Coordinates must be finite numbers.";
            return false;
        }

        return true;
    }

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));
}
