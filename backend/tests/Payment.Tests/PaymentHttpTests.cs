using System.Net;
using System.Net.Http.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Payment.Tests;

public sealed class PaymentHttpTests
{
    [Theory]
    [InlineData("SUCCESS", HttpStatusCode.OK)]
    [InlineData("DECLINE", HttpStatusCode.OK)]
    [InlineData("TRANSIENT_503", HttpStatusCode.ServiceUnavailable)]
    [InlineData("TIMEOUT_BEFORE_EFFECT", HttpStatusCode.GatewayTimeout)]
    [InlineData("TIMEOUT_AFTER_EFFECT", HttpStatusCode.GatewayTimeout)]
    [InlineData("SLOW_SUCCESS", HttpStatusCode.OK)]
    [InlineData("invalid", HttpStatusCode.BadRequest)]
    public async Task Documented_provider_mode_returns_expected_http_status(string mode, HttpStatusCode expected)
    {
        await using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder => builder.UseEnvironment("Development"));
        using var client = factory.CreateClient();
        var request = new PaymentCommand(Guid.NewGuid(), "Authorize", 1000, "USD", mode);
        var response = await client.PostAsJsonAsync("/dev/payment/operations/auth", request);
        Assert.Equal(expected, response.StatusCode);
        if (mode == "TIMEOUT_AFTER_EFFECT")
        {
            var replay = await client.PostAsJsonAsync("/dev/payment/operations/auth", request with { Mode = "SUCCESS" });
            Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
            var firstBody = await response.Content.ReadFromJsonAsync<Payment.Domain.PaymentCommandResult>();
            var replayBody = await replay.Content.ReadFromJsonAsync<Payment.Domain.PaymentCommandResult>();
            Assert.Equal(firstBody!.ProviderEffectId, replayBody!.ProviderEffectId);
        }
    }

    [Fact]
    public async Task Fault_endpoint_is_absent_outside_development()
    {
        await using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder => builder.UseEnvironment("Testing"));
        using var client = factory.CreateClient();
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsJsonAsync("/dev/payment/operations/auth",
            new PaymentCommand(Guid.NewGuid(), "Authorize", 1000, "USD", "SUCCESS"))).StatusCode);
    }
    [Theory]
    [InlineData("999")]
    [InlineData("-1")]
    public async Task Undefined_numeric_mode_is_rejected_for_new_and_replayed_commands(string mode)
    {
        await using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder => builder.UseEnvironment("Development"));
        using var client = factory.CreateClient();
        var request = new PaymentCommand(Guid.NewGuid(), "Authorize", 1000, "USD", "SUCCESS");
        var first = await client.PostAsJsonAsync("/dev/payment/operations/key", request);
        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        var invalidReplay = await client.PostAsJsonAsync("/dev/payment/operations/key", request with { Mode = mode });
        Assert.Equal(HttpStatusCode.BadRequest, invalidReplay.StatusCode);
        var invalidNew = await client.PostAsJsonAsync("/dev/payment/operations/new-key", request with { TripId = Guid.NewGuid(), Mode = mode });
        Assert.Equal(HttpStatusCode.BadRequest, invalidNew.StatusCode);
        var validReplay = await client.PostAsJsonAsync("/dev/payment/operations/key", request);
        Assert.Equal(HttpStatusCode.OK, validReplay.StatusCode);
        var original = (await first.Content.ReadFromJsonAsync<Payment.Domain.PaymentCommandResult>())!;
        var replayed = (await validReplay.Content.ReadFromJsonAsync<Payment.Domain.PaymentCommandResult>())!;
        Assert.Equal(original.OperationId, replayed.OperationId);
        Assert.Equal(original.ProviderEffectId, replayed.ProviderEffectId);
    }

}
