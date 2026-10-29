using System.Net.Http.Headers;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;

namespace RideHailing.Security;

public static class AuthorityHttpClient
{
    public static void Validate(IConfiguration config, IHostEnvironment environment, string name)
    {
        var address = config[$"{name}:BaseUrl"];
        var token = config[$"{name}:BearerToken"];
        if (string.IsNullOrWhiteSpace(address) || string.IsNullOrWhiteSpace(token))
            throw new InvalidOperationException($"{name}:BaseUrl and {name}:BearerToken are required.");
        if (!Uri.TryCreate(address, UriKind.Absolute, out var uri))
            throw new InvalidOperationException($"{name}:BaseUrl must be an absolute URI.");
        if (uri.Scheme != "https" && !(environment.IsDevelopment() && uri.Scheme == "http"))
            throw new InvalidOperationException("Authority transport requires HTTPS outside Development.");
        if (!string.IsNullOrEmpty(uri.UserInfo) || !string.IsNullOrEmpty(uri.Query) || !string.IsNullOrEmpty(uri.Fragment))
            throw new InvalidOperationException("Authority address must not contain credentials, query or fragment.");
    }

    public static void AddAuthorityClient(this IServiceCollection services, IConfiguration config, IHostEnvironment environment, string name)
    {
        services.AddHttpClient(name, client =>
        {
            client.Timeout = TimeSpan.FromSeconds(5);
            var address = config[$"{name}:BaseUrl"];
            var token = config[$"{name}:BearerToken"];
            if (string.IsNullOrWhiteSpace(address) || string.IsNullOrWhiteSpace(token)) return;
            Validate(config, environment, name);
            client.BaseAddress = new Uri(address, UriKind.Absolute);
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);
        }).ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false });
    }
}
