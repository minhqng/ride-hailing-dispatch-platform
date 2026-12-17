using Matching.Infrastructure;
using StackExchange.Redis;

namespace Matching.Tests;

public sealed class DiscoveryTaxonomyTests
{
#pragma warning disable CS0618 // Obsolete string ctors are the only public construction path on the pinned client.
    private static RedisServerException WrongType() =>
        new("WRONGTYPE Operation against a key holding the wrong kind of value");

    private static RedisServerException OtherServerError() =>
        new("ERR unknown command `GEOSEARCHX`");

    private static RedisConnectionException ConnectionLoss() =>
        new(ConnectionFailureType.UnableToConnect, "No connection is available to service this operation");
#pragma warning restore CS0618

    [Fact]
    public void TimeoutShape_MapsToStableTimeoutReason()
    {
        // Plain TimeoutException and the pinned RedisTimeoutException share one arm:
        // both are dependency timeouts, never cancellations, never business results.
        Assert.Equal("degraded:redis-timeout", CandidateDiscoveryAdapter.ClassifyDependencyFailure(new TimeoutException("slow")));
    }

    [Fact]
    public void PinnedClientTimeoutInstance_MapsToTimeoutReason()
    {
#pragma warning disable CS0618 // String ctors are the only public construction path on the pinned client.
        var timeout = new RedisTimeoutException("Timeout performing GEOSEARCH (300ms)", CommandStatus.Sent);
#pragma warning restore CS0618
        Assert.Equal("degraded:redis-timeout", CandidateDiscoveryAdapter.ClassifyDependencyFailure(timeout));
    }

    [Fact]
    public void PinnedClientTimeout_DerivesTimeoutException()
    {
        Assert.True(typeof(RedisTimeoutException).IsSubclassOf(typeof(TimeoutException)));
        Assert.False(typeof(RedisTimeoutException).IsSubclassOf(typeof(RedisException)));
    }

    [Fact]
    public void ConnectionLoss_MapsToUnavailable()
    {
        Assert.Equal("degraded:redis-unavailable", CandidateDiscoveryAdapter.ClassifyDependencyFailure(ConnectionLoss()));
    }

    [Fact]
    public void GeoWrongType_MapsToWrongTypeReason()
    {
        Assert.Equal("degraded:projection-wrongtype", CandidateDiscoveryAdapter.ClassifyDependencyFailure(WrongType()));
    }

    [Fact]
    public void OtherServerError_MapsToGenericError()
    {
        Assert.Equal("degraded:redis-error", CandidateDiscoveryAdapter.ClassifyDependencyFailure(OtherServerError()));
    }

    [Fact]
    public void Shutdown_MapsToShutdownReason()
    {
        Assert.Equal("degraded:redis-shutdown",
            CandidateDiscoveryAdapter.ClassifyDependencyFailure(new ObjectDisposedException("mux")));
    }

    [Fact]
    public void NonDependencyFailure_StaysLoud()
    {
        // The classifier must never swallow programming errors into degraded results.
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            CandidateDiscoveryAdapter.ClassifyDependencyFailure(new InvalidOperationException("bug")));
    }

    [Fact]
    public void MemberWrongType_IsIsolated()
    {
        Assert.True(CandidateDiscoveryAdapter.IsIsolatedMemberFailure(WrongType()));
    }

    [Fact]
    public void MemberNonWrongType_StaysWholeDiscovery()
    {
        Assert.False(CandidateDiscoveryAdapter.IsIsolatedMemberFailure(OtherServerError()));
        Assert.False(CandidateDiscoveryAdapter.IsIsolatedMemberFailure(ConnectionLoss()));
        Assert.False(CandidateDiscoveryAdapter.IsIsolatedMemberFailure(new TimeoutException("slow")));
        Assert.False(CandidateDiscoveryAdapter.IsIsolatedMemberFailure(new ObjectDisposedException("mux")));
    }

    [Fact]
    public void MetadataBatchSize_IsPositiveAndBounded()
    {
        Assert.InRange(CandidateDiscoveryAdapter.MetadataBatchSize, 1, 100);
    }
}
