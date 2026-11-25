using Notification;

namespace Notification.Tests;

/// <summary>
/// C review-loop proof that the notification reconnect budget is episodic, not
/// lifetime-capped. Three spaced outages separated by a successful (re)connect
/// must never fault the worker; only three CONSECUTIVE failures do.
/// </summary>
public sealed class NotificationMessageWorkerTests
{
    [Fact]
    public void Spaced_outages_never_exhaust_the_budget()
    {
        var budget = new ReconnectBudget(3);

        for (var outage = 0; outage < 3; outage++)
        {
            Assert.False(budget.RecordFailure().IsTerminal);
            Assert.False(budget.RecordFailure().IsTerminal);
            budget.RecordSuccess();
            Assert.Equal(0, budget.ConsecutiveFailures);
        }

        // The old lifetime counter would fault on the 3rd failure ever seen.
        Assert.False(budget.RecordFailure().IsTerminal);
        Assert.False(budget.RecordFailure().IsTerminal);
    }

    [Fact]
    public void Three_consecutive_failures_fault_observably()
    {
        var budget = new ReconnectBudget(3);

        Assert.Equal(new ReconnectDecision(1, false), budget.RecordFailure());
        Assert.Equal(new ReconnectDecision(2, false), budget.RecordFailure());
        Assert.Equal(new ReconnectDecision(3, true), budget.RecordFailure());
    }
}
