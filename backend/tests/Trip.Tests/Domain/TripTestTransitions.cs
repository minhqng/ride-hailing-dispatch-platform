using System.Reflection;
using System.Runtime.ExceptionServices;
using Trip.Domain;

namespace Trip.Tests.Domain;

// Test-only access to the private Trip.TransitionTo structural core.
//
// Lives ONLY in Trip.Tests: no reflection helper exists in production code,
// and no production test-hook API was introduced. The helper fails loudly if
// the private core's signature changes, and it freezes the encapsulation
// repair by requiring the core to stay private.
internal static class TripTestTransitions
{
    private static readonly MethodInfo TransitionMethod = Resolve();

    private static MethodInfo Resolve()
    {
        var method = typeof(Trip.Domain.Trip).GetMethod(
            "TransitionTo",
            BindingFlags.Instance | BindingFlags.NonPublic,
            binder: null,
            types: [typeof(TripState), typeof(DateTime)],
            modifiers: null);

        if (method is null)
        {
            throw new InvalidOperationException(
                "Trip.TransitionTo(TripState, DateTime) was not found. " +
                "The test-only transition helper requires the exact private core signature.");
        }

        if (!method.IsPrivate)
        {
            throw new InvalidOperationException(
                "Trip.TransitionTo must remain private: the generic transition core " +
                "must not be callable by arbitrary production code.");
        }

        return method;
    }

    public static void TransitionTo(Trip.Domain.Trip trip, TripState target, DateTime nowUtc)
    {
        ArgumentNullException.ThrowIfNull(trip);

        try
        {
            TransitionMethod.Invoke(trip, [target, nowUtc]);
        }
        catch (TargetInvocationException ex) when (ex.InnerException is not null)
        {
            ExceptionDispatchInfo.Capture(ex.InnerException).Throw();
            throw;
        }
    }
}
