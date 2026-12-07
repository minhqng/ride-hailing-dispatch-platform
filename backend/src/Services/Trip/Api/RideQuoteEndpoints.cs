using System.Text.Json;
using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Infrastructure.Persistence;

namespace Trip.Api;

// POST /quotes: authenticated Rider, short-lived server-owned price lock.
// The response carries the complete additive breakdown; the row in
// trip_quotes carries the same frozen snapshot + route hash so CreateRide can
// redeem the exact price without re-pricing. A routing outage in Production
// fails closed with ROUTE_UNAVAILABLE. Without a Trip database the preview
// still works but is not redeemable.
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
        string QuoteVersion,
        PricingBreakdownDto Pricing,
        string? PromoCode,
        string DistanceSource,
        IReadOnlyList<GeoDto> Stops)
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
            quote.QuoteVersion,
            PricingBreakdownDto.From(quote.Fare),
            quote.PromoCode,
            quote.DistanceSource,
            quote.Stops.Select(stop => new GeoDto(stop.Latitude, stop.Longitude)).ToArray());
    }

    private static async Task<IResult> HandleQuoteAsync(
        HttpContext http, TripDbContext db, TripPricingService pricing,
        MembershipService membership, CancellationToken ct)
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
                !TryReadOptionalString(root, "paymentMethod", out var paymentMethod, out fieldError) ||
                !TryReadOptionalString(root, "promoCode", out var promoCode, out fieldError) ||
                !TryReadStops(root, out var requestedStops, out fieldError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    fieldError ?? "The request is invalid.");
            }

            GeoPoint pickupPoint;
            GeoPoint dropoffPoint;
            IReadOnlyList<GeoPoint> stops;
            try
            {
                pickupPoint = new GeoPoint(pickupLatitude!.Value, pickupLongitude!.Value);
                dropoffPoint = new GeoPoint(dropoffLatitude!.Value, dropoffLongitude!.Value);
                stops = TripStops.Validate(requestedStops, pickupPoint, dropoffPoint);
            }
            catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
            {
                return BadRequest(http, ErrorCodes.ValidationFailed, ex.Message);
            }

            if (!TripServiceTier.TryNormalize(serviceTier, out var tier))
                return BadRequest(http, ErrorCodes.ValidationFailed, "Unknown service tier.");
            if (!TripPaymentMethod.TryNormalize(paymentMethod, out var payment))
                return BadRequest(http, ErrorCodes.ValidationFailed, "Unknown payment method.");

            var now = DateTime.UtcNow;
            var quoteRiderId = RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var authenticatedRider)
                ? authenticatedRider
                : null;
            var benefit = quoteRiderId is null
                ? MembershipBenefit.Bronze
                : await membership.GetBenefitAsync(quoteRiderId, now, ct).ConfigureAwait(false);
            var outcome = await pricing.PriceAsync(
                pickupPoint, dropoffPoint, now, tier, promoCode,
                cancellationToken: ct, membership: benefit, stops: stops).ConfigureAwait(false);

            if (outcome.Status == PricingStatus.RouteUnavailable)
            {
                return Results.Json(new ErrorEnvelope(
                    outcome.ErrorCode ?? ErrorCodes.RouteUnavailable,
                    outcome.Message ?? "A route could not be calculated; retry the request.",
                    RetryDirectives.RetrySameCommand,
                    null,
                    http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable);
            }

            if (outcome.Status is PricingStatus.PromoRejected or PricingStatus.ValidationFailure)
            {
                return BadRequest(http, outcome.ErrorCode ?? ErrorCodes.ValidationFailed,
                    outcome.Message ?? "The request is invalid.");
            }

            if (outcome.Pricing is null || outcome.Route is null)
                return BadRequest(http, ErrorCodes.ValidationFailed, "The request could not be priced.");

            var quote = new RideQuote(
                Guid.NewGuid(),
                FareSnapshot.FromPricing(outcome.Pricing, now) with
                {
                    DistanceSource = outcome.Route.Source,
                    RouteHash = outcome.Route.RouteHash,
                },
                outcome.Route.DistanceMeters / 1000.0,
                EtaMinutes(outcome.Route.DistanceMeters),
                now.Add(RideQuotePolicy.Ttl),
                RideQuotePolicy.QuoteVersion)
            {
                ServiceTier = tier,
                PaymentMethod = payment,
                PromoCode = outcome.Pricing.PromoCode,
                RouteHash = outcome.Route.RouteHash,
                DistanceSource = outcome.Route.Source,
                Stops = stops,
            };

            if (RiderIdentity.TryGetAuthenticatedRiderId(http.User, out var riderId))
            {
                var hasDatabase = HasDatabase(db);
                var persisted = await TryPersistQuoteAsync(
                    db, riderId, quote, pickupPoint, dropoffPoint, ct).ConfigureAwait(false);
                if (hasDatabase && !persisted)
                {
                    return Results.Json(new ErrorEnvelope(
                        ErrorCodes.InfrastructureError,
                        "The quote could not be persisted; retry the request.",
                        RetryDirectives.RetrySameCommand,
                        null,
                        http.TraceIdentifier), statusCode: StatusCodes.Status503ServiceUnavailable);
                }
            }

            return Results.Ok(RideQuoteDto.FromDomain(quote));
        }
    }

    private static int EtaMinutes(double distanceMeters)
    {
        var distanceKm = distanceMeters / 1000.0;
        var eta = (int)Math.Ceiling(distanceKm / RideQuotePolicy.AssumedAverageSpeedKmPerHour * 60.0);
        return Math.Max(RideQuotePolicy.MinimumEtaMinutes, eta);
    }

    private static async Task<bool> TryPersistQuoteAsync(
        TripDbContext db, string riderId, RideQuote quote,
        GeoPoint pickup, GeoPoint dropoff, CancellationToken ct)
    {
        try
        {
            db.Quotes.Add(TripQuote.Create(
                quote, riderId, pickup, dropoff,
                quote.ServiceTier, quote.PaymentMethod, quote.Fare.FrozenAt));
            await db.SaveChangesAsync(ct).ConfigureAwait(false);
            return true;
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            // Without a configured provider the preview remains read-only.
            // With a provider the caller turns this into a retryable 503 so a
            // client never receives a quoteId that cannot be redeemed.
            return false;
        }
    }

    private static bool HasDatabase(TripDbContext db)
    {
        try
        {
            return db.Database.ProviderName is not null;
        }
        catch (InvalidOperationException)
        {
            return false;
        }
    }

    // Optional ordered intermediate stops. Absent/null keeps the legacy
    // pickup/dropoff contract; the array shape and coordinate range are
    // validated here, adjacency against pickup/dropoff by TripStops.
    private static bool TryReadStops(
        JsonElement root, out IReadOnlyList<GeoPoint> stops, out string? error)
    {
        stops = Array.Empty<GeoPoint>();
        error = null;

        if (!root.TryGetProperty("stops", out var element) || element.ValueKind == JsonValueKind.Null)
        {
            return true;
        }

        if (element.ValueKind != JsonValueKind.Array)
        {
            error = "stops must be an array of latitude/longitude points.";
            return false;
        }

        if (element.GetArrayLength() > TripStops.MaxStops)
        {
            error = $"At most {TripStops.MaxStops} stops are allowed.";
            return false;
        }

        var parsed = new List<GeoPoint>(element.GetArrayLength());
        foreach (var stop in element.EnumerateArray())
        {
            if (stop.ValueKind != JsonValueKind.Object ||
                !stop.TryGetProperty("latitude", out var latitude) ||
                !stop.TryGetProperty("longitude", out var longitude) ||
                latitude.ValueKind != JsonValueKind.Number ||
                longitude.ValueKind != JsonValueKind.Number ||
                !latitude.TryGetDouble(out var lat) ||
                !longitude.TryGetDouble(out var lon) ||
                !double.IsFinite(lat) || !double.IsFinite(lon))
            {
                error = "Each stop requires finite latitude and longitude.";
                return false;
            }

            try
            {
                parsed.Add(new GeoPoint(lat, lon));
            }
            catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
            {
                error = ex.Message;
                return false;
            }
        }

        stops = parsed;
        return true;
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
        JsonElement point, string name, out double? value, out string? error)
    {
        value = null;
        error = null;

        if (!point.TryGetProperty(name, out var element))
        {
            error = "Pickup and dropoff latitude/longitude are required.";
            return false;
        }

        // TryGetDouble rejects 1e400/overflow. The finite check keeps any
        // representation the parser might accept out of the domain layer.
        if (element.ValueKind != JsonValueKind.Number ||
            !element.TryGetDouble(out var parsed) ||
            !double.IsFinite(parsed))
        {
            error = "Coordinates must be finite numbers.";
            return false;
        }

        value = parsed;
        return true;
    }

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));
}
