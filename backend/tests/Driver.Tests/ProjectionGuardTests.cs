using Driver.Domain;
using Driver.Infrastructure;

namespace Driver.Tests;

// B-W04-05/06/07: metadata shape + atomic script + reorder guards (RHI-011/012).
// Real-Redis execution blocked on client package (owner C); guards tested pure here.
public sealed class ProjectionGuardTests
{
    [Fact]
    public void OldVersion_DoesNotRegress()
    {
        // v9 RESERVED then v8 AVAILABLE → stays RESERVED.
        Assert.True(ProjectionGuard.ShouldApplyState(8, 9));
        Assert.False(ProjectionGuard.ShouldApplyState(9, 8));
        Assert.False(ProjectionGuard.ShouldApplyState(9, 9));
    }

    [Fact]
    public void OldLocation_DoesNotBecomeNewest()
    {
        var at = DateTime.UtcNow;
        // seq20 then seq19 same session → stays seq20.
        Assert.False(ProjectionGuard.ShouldApplyLocation("s1", 20, at, "s1", 19, at.AddSeconds(-5)));
        Assert.True(ProjectionGuard.ShouldApplyLocation("s1", 19, at.AddSeconds(-5), "s1", 20, at));
    }

    [Fact]
    public void DifferentSession_OlderCapturedAtDoesNotWin()
    {
        var newer = DateTime.UtcNow;
        var older = newer.AddMinutes(-5);
        Assert.False(ProjectionGuard.ShouldApplyLocation("s1", 20, newer, "s2", 1, older));
        Assert.True(ProjectionGuard.ShouldApplyLocation("s1", 20, older, "s2", 1, newer));
    }

    [Fact]
    public void SameSessionSameSeq_NewerCapturedAtWins()
    {
        var at = DateTime.UtcNow;
        Assert.False(ProjectionGuard.ShouldApplyLocation("s1", 20, at, "s1", 20, at.AddSeconds(-5)));
        Assert.True(ProjectionGuard.ShouldApplyLocation("s1", 20, at.AddSeconds(-5), "s1", 20, at));
    }

    [Fact]
    public void SameVersion_NewerLocationStillApplies()
    {
        // Location does not bump aggregate version: version-equal update
        // must not be rejected outright; freshness guard decides.
        var at = DateTime.UtcNow;
        Assert.False(ProjectionGuard.ShouldApplyState(5, 5));
        Assert.True(ProjectionGuard.ShouldApplyLocation("s1", 19, at.AddSeconds(-5), "s1", 20, at));
    }

    [Fact]
    public void RedisFunction_AtomicGuardShape()
    {
        var s = RedisProjectionFunction.Script;
        Assert.Contains("aggregateVersion", s);
        Assert.Contains("deviceSessionId", s);
        Assert.Contains("capturedAt", s);
        Assert.Contains("GEOADD", s);
        Assert.Contains("ZREM", s);
        Assert.Contains("if ver < storedVer", s);
    }
}
