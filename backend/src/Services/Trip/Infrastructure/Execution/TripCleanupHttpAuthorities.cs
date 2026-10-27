using System.Net;
using System.Net.Http.Json;
using System.Text.Json;

namespace Trip.Infrastructure.Execution;

/// <summary>
/// Development Driver service release transport for the cleanup executor. The Driver
/// service stays the sole writer of its own database: Trip supplies the exact
/// fenced identity (driverId, tripId, reservationId) and Driver classifies
/// staleness itself. The bearer credential comes from configuration only —
/// there is no built-in development identity, header magic, or fake issuer.
/// </summary>
public sealed class HttpDriverReleaseAuthority(HttpClient httpClient) : IDriverReleaseAuthority
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public async Task<DriverReleaseVerdict> ReleaseAsync(
        DriverReleaseInvocation invocation, CancellationToken cancellationToken)
    {
        using var response = await httpClient.PostAsJsonAsync(
            "internal/driver/release",
            new InternalReleaseBody(invocation.TripId, invocation.DriverId, invocation.ReservationId),
            JsonOptions, cancellationToken);
        var body = response.Content.Headers.ContentType?.MediaType == "application/json"
            ? await response.Content.ReadFromJsonAsync<JsonElement>(JsonOptions, cancellationToken)
            : JsonElementExtensions.Empty;
        return response.StatusCode switch
        {
            HttpStatusCode.OK => (body.GetPropertyOrDefault("outcome") ?? "") switch
            {
                "Released" => new DriverReleaseVerdict.Released(),
                "ReplayAlreadyReleased" => new DriverReleaseVerdict.ReplayAlreadyReleased(),
                "NotFound" => new DriverReleaseVerdict.NotFound(),
                "NotApplicable" => new DriverReleaseVerdict.NotApplicable(body.GetPropertyOrDefault("detail") ?? ""),
                _ => new DriverReleaseVerdict.Unknown($"Driver returned 200 with outcome '{body.GetPropertyOrDefault("outcome")}'."),
            },
            HttpStatusCode.Conflict => new DriverReleaseVerdict.StaleReservationConflict(
                body.GetPropertyOrDefault("detail") ?? "Driver rejected the release as stale."),
            HttpStatusCode.BadRequest => new DriverReleaseVerdict.ValidationFailure(
                body.GetPropertyOrDefault("detail") ?? "Driver validation rejected the release identity."),
            HttpStatusCode.ServiceUnavailable => new DriverReleaseVerdict.Unknown(
                body.GetPropertyOrDefault("code") == "UNKNOWN_COMMIT"
                    ? "Driver reported UNKNOWN_COMMIT (possible commit); retrying same identity."
                    : "Driver service unavailable (503)."),
            _ => new DriverReleaseVerdict.Unknown(
                $"Driver release transport returned {(int)response.StatusCode}; retrying same identity."),
        };
    }

    private sealed record InternalReleaseBody(Guid TripId, string DriverId, Guid ReservationId);
}

/// <summary>
/// Payment service void transport for the cleanup executor. It targets the
/// only Payment wire that exists today — the Development-gated operations
/// surface — and is registered ONLY in Development when Trip has a Payment
/// base address. Completion of VoidAuthorization
/// obligations in production additionally needs a Payment-owned production
/// void endpoint plus service authentication (open dependency, Payment/Member
/// C owner); until then the executor never claims VoidAuthorization rows and
/// they stay visibly pending.
///
/// The canonical identity is preserved: the void operation key is derived
/// deterministically from the authorization key so transport retries never
/// mint a new operation, and only the durable reconcile verdict (VOIDED)
/// settles the obligation — the POST body is never taken as proof.
/// </summary>
public sealed class HttpPaymentVoidAuthority(HttpClient httpClient) : IPaymentVoidAuthority
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);
    public const string CleanupVoidProviderMode = "Success";

    public static string DeriveVoidOperationKey(string authorizationOperationKey) =>
        Trip.Application.TripWorkflow.VoidOperationKey(authorizationOperationKey);

    public async Task<PaymentVoidVerdict> VoidAsync(
        PaymentVoidInvocation invocation, CancellationToken cancellationToken)
    {
        var voidOperationKey = DeriveVoidOperationKey(invocation.AuthorizationOperationKey);
        using var response = await httpClient.PostAsJsonAsync(
            $"dev/payment/operations/{Uri.EscapeDataString(voidOperationKey)}",
            new PaymentVoidCommand(
                invocation.TripId, "Void", invocation.AmountMinor, invocation.Currency,
                CleanupVoidProviderMode, invocation.AuthorizationOperationKey),
            JsonOptions, cancellationToken);

        JsonElement? body = null;
        if (response.Content.Headers.ContentType?.MediaType == "application/json")
            body = await response.Content.ReadFromJsonAsync<JsonElement>(JsonOptions, cancellationToken);
        // The owning API uses "code" for transition refusals and "errorCode"
        // for ledger conflicts. A refused immutable request must never be
        // reconciled by key alone: that key may belong to a different request.
        var code = body?.GetPropertyOrDefault("code") ?? body?.GetPropertyOrDefault("errorCode");
        switch (response.StatusCode)
        {
            case HttpStatusCode.OK or HttpStatusCode.Conflict when code == "PAYMENT_NOT_AUTHORIZED":
                // Wrong authorization identity — Payment refused to bind this
                // void. The obligation is retained with refusal diagnostics.
                return new PaymentVoidVerdict.PermanentFailure("PAYMENT_NOT_AUTHORIZED (wrong authorization identity).");
            case HttpStatusCode.Conflict when code is
                "IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST" or
                "PAYMENT_TERMINAL_OPERATION_EXISTS" or
                "PAYMENT_AUTHORIZATION_EXISTS" or
                "PAYMENT_TRANSITION_CONFLICT":
                return new PaymentVoidVerdict.PermanentFailure($"{code} (Payment refused this void).");
            case HttpStatusCode.Conflict:
                return new PaymentVoidVerdict.Unknown("Payment returned an unrecognized conflict; void binding is unconfirmed.");
            case HttpStatusCode.OK when code is null:
                break;
            case HttpStatusCode.ServiceUnavailable:
                return new PaymentVoidVerdict.Unknown("Payment transient failure (503); retrying same key.");
            case HttpStatusCode.GatewayTimeout:
                return new PaymentVoidVerdict.Unknown("Payment outcome unknown (504); retrying same key.");
            default:
                return new PaymentVoidVerdict.Unknown($"Payment void transport returned {(int)response.StatusCode}; retrying same key.");
        }

        // Confirm from the durable repository state, never from the POST body.
        using var reconcile = await httpClient.GetAsync(
            $"dev/payment/operations/{Uri.EscapeDataString(voidOperationKey)}/reconcile", cancellationToken);
        if (!reconcile.IsSuccessStatusCode)
            return new PaymentVoidVerdict.Unknown($"Payment reconciliation unavailable ({(int)reconcile.StatusCode}).");
        var reconciled = await reconcile.Content.ReadFromJsonAsync<JsonElement>(JsonOptions, cancellationToken);
        var outcome = reconciled.GetPropertyOrDefault("outcome");
        return outcome switch
        {
            "VOIDED" => new PaymentVoidVerdict.Voided(),
            "PENDING" => new PaymentVoidVerdict.Unknown("Payment operation still pending; retrying same key."),
            "REQUIRES_REVIEW" => new PaymentVoidVerdict.TransientFailure("Payment provider state requires review; retrying with operator follow-up."),
            _ => new PaymentVoidVerdict.PermanentFailure($"Provider settled '{outcome}' without a void effect; no completion invented."),
        };
    }

    private sealed record PaymentVoidCommand(
        Guid TripId, string OperationType, long AmountMinor, string Currency, string Mode, string AuthorizationOperationKey);
}

internal static class JsonElementExtensions
{
    internal static readonly JsonElement Empty = default;

    /// <summary>Null when the member is missing (never fabricates a value).</summary>
    internal static string? GetPropertyOrDefault(this JsonElement element, string name)
    {
        if (element.ValueKind != JsonValueKind.Object) return null;
        if (element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value))
        {
            return value.ValueKind switch
            {
                JsonValueKind.Null => null,
                JsonValueKind.String => value.GetString(),
                JsonValueKind.Number => value.GetRawText(),
                JsonValueKind.True => "true",
                JsonValueKind.False => "false",
                _ => value.GetRawText(),
            };
        }
        return null;
    }
}
