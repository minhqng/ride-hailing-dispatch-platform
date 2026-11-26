using System.Diagnostics;

namespace RideHailing.Observability;

/// <summary>Only observer work belongs inside this boundary. Business work,
/// cancellation checks and persistence must remain outside it.</summary>
internal static class SafeTelemetry
{
    public static void Try(Action observe)
    {
        try { observe(); }
        catch (Exception) { /* Observer failure must not become business failure. */ }
    }

    public static Scope Start(Func<Activity?> start)
    {
        var parent = Activity.Current;
        try { return new(start(), parent); }
        catch (Exception)
        {
            Try(() => Activity.Current = parent);
            return new(null, parent);
        }
    }

    internal sealed class Scope : IDisposable
    {
        private readonly Activity? _activity;
        private readonly Activity? _parent;
        internal Scope(Activity? activity, Activity? parent) { _activity = activity; _parent = parent; }
        public void SetTag(string name, object? value) => Try(() => _activity?.SetTag(name, value));
        public void SetStatus(ActivityStatusCode status, string? description = null) =>
            Try(() => _activity?.SetStatus(status, description));
        public static implicit operator Activity?(Scope? scope) => scope?._activity;
        public void Dispose()
        {
            try { Try(() => _activity?.Dispose()); }
            finally { if (Activity.Current == _activity) Try(() => Activity.Current = _parent); }
        }
    }
}
