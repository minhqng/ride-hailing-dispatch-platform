namespace Matching.Infrastructure;

/// <summary>
/// Driver authority client boundary: a typed HttpClient shell. Matching never writes the Driver DB.
/// </summary>
public sealed class DriverApiClient
{
    private readonly HttpClient _http;

    public DriverApiClient(HttpClient http)
    {
        _http = http;
    }

    public Uri? BaseAddress => _http.BaseAddress;
}
