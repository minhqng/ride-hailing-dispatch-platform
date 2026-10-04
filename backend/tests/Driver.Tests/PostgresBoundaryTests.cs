namespace Driver.Tests;

// B-W03-03: real PostgreSQL primitives (conditional update + unique/partial
// unique) require Testcontainers packages owned by C
// (Directory.Packages.props). Placeholder only — must NOT fake proof
// with in-memory locks. Blocked: see docs/draft/member-b/w03-skeleton/B-W03-blocked.md.
public sealed class PostgresBoundaryTests
{
    [Fact(Skip = "Blocked: needs Testcontainers.PostgreSQL (owner C). See docs/draft/member-b/w03-skeleton/B-W03-blocked.md.")]
    public void ConditionalUpdate_Placeholder()
    {
    }
}
