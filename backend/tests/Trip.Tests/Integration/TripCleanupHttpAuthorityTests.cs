using System.Net;
using System.Net.Http.Json;
using Trip.Infrastructure.Execution;

namespace Trip.Tests.Integration;

public sealed class TripCleanupHttpAuthorityTests
{
    [Theory]
    [InlineData(null)]
    [InlineData("PAYMENT_UNRECOGNIZED_CONFLICT")]
    public async Task Unknown_payment_conflict_never_uses_key_only_reconciliation(string? code)
    {
        using var transport = new ConflictTransport(code);
        using var client = new HttpClient(transport) { BaseAddress = new Uri("http://payment.test/") };
        var verdict = await new HttpPaymentVoidAuthority(client).VoidAsync(
            new("authorization", Guid.NewGuid(), 1000, "VND"), CancellationToken.None);

        Assert.IsType<PaymentVoidVerdict.Unknown>(verdict);
        Assert.Equal(1, transport.Requests);
    }

    private sealed class ConflictTransport(string? code) : HttpMessageHandler
    {
        public int Requests { get; private set; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests++;
            Assert.Equal(HttpMethod.Post, request.Method);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.Conflict)
            {
                Content = JsonContent.Create(new { errorCode = code }),
            });
        }
    }
}
