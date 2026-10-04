namespace Matching.Infrastructure;

/// <summary>
/// Driver authority client boundary (B-W03-02).
/// Typed HttpClient shell only. No Reserve/Release logic (W06/W07).
/// Matching never writes Driver DB directly (01 §2.4).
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
