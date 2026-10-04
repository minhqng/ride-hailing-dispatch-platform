using System.Diagnostics;

namespace RideHailing.Messaging;

/// <summary>
/// W3C trace context transport metadata helpers. Business correlation remains
/// in MessageEnvelopeV1 and must not be substituted with a trace ID.
/// </summary>
public static class TraceContextHeaders
{
    public const string TraceParent = "traceparent";
    public const string TraceState = "tracestate";

    public static IReadOnlyDictionary<string, string> Capture(Activity? activity = null)
    {
        activity ??= Activity.Current;
        if (activity is null || activity.IdFormat != ActivityIdFormat.W3C)
            return new Dictionary<string, string>();

        var headers = new Dictionary<string, string>();
        if (!string.IsNullOrWhiteSpace(activity.Id))
            headers[TraceParent] = activity.Id;
        if (!string.IsNullOrWhiteSpace(activity.TraceStateString))
            headers[TraceState] = activity.TraceStateString;
        return headers;
    }

    public static ActivityContext Extract(IReadOnlyDictionary<string, string?> headers)
    {
        var traceParent = headers.FirstOrDefault(pair =>
            string.Equals(pair.Key, TraceParent, StringComparison.OrdinalIgnoreCase)).Value;
        var traceState = headers.FirstOrDefault(pair =>
            string.Equals(pair.Key, TraceState, StringComparison.OrdinalIgnoreCase)).Value;
        return ActivityContext.TryParse(traceParent, traceState, isRemote: true, out var context)
            ? context
            : default;
    }
}
