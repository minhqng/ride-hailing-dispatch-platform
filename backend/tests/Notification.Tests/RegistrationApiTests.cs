using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Claims;
using System.Text;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.Configuration;
using Microsoft.IdentityModel.Tokens;
using Testcontainers.PostgreSql;

namespace Notification.Tests;

public sealed class RegistrationApiTests
{
    private const string Key = "notification-api-fixture-key-32-characters-minimum";
    [Fact]
    public async Task Real_api_requires_identity_and_scopes_updates_to_account()
    {
        await using var database = new PostgreSqlBuilder("postgres:18.6").Build(); await database.StartAsync();
        await using var app = new WebApplicationFactory<Program>().WithWebHostBuilder(builder => {
            builder.UseEnvironment("Testing");
            builder.UseSetting("ConnectionStrings:Notification", database.GetConnectionString());
            builder.UseSetting("Registration:Enabled", "true");
            builder.UseSetting("Auth:Issuer", "test");
            builder.UseSetting("Auth:Audience", "notification");
            builder.UseSetting("Auth:SigningKey", Key);
        });
        using var client = app.CreateClient(); var installation = Guid.NewGuid(); var path = "/notifications/installations/" + installation;
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.PutAsJsonAsync(path, new { token = "test-device" })).StatusCode);
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token("rider", "Rider"));
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsJsonAsync(path, new { token = "test-device" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PutAsJsonAsync(path, new { token = "" })).StatusCode);
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token("other", "Driver"));
        Assert.Equal(HttpStatusCode.Conflict, (await client.PutAsJsonAsync(path, new { token = "other-device" })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync(path)).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PutAsJsonAsync(path, new { token = "other-device" })).StatusCode);
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token("admin", "Admin"));
        Assert.Equal(HttpStatusCode.Forbidden, (await client.PutAsJsonAsync(path, new { token = "other-device" })).StatusCode);
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token("rider", "Rider"));
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync(path)).StatusCode);
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", Token("other", "Driver"));
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsJsonAsync(path, new { token = "other-device" })).StatusCode);
    }
    private static string Token(string sub, string role) => new JwtSecurityTokenHandler().WriteToken(new JwtSecurityToken(
        "test", "notification", [new Claim("sub",sub),new Claim("role",role)], expires: DateTime.UtcNow.AddMinutes(5),
        signingCredentials: new SigningCredentials(new SymmetricSecurityKey(Encoding.UTF8.GetBytes(Key)), SecurityAlgorithms.HmacSha256)));
}
