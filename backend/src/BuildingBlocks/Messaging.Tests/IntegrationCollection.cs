using Xunit;

namespace Messaging.Tests;

[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class IntegrationCollection
{
    public const string Name = "Messaging integration (container-backed)";
}
