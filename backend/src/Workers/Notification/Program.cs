using Npgsql;
using Notification;

var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddSingleton<NotificationStore>();
var notificationConnectionString = builder.Configuration.GetConnectionString("Notification")
    ?? Environment.GetEnvironmentVariable("NOTIFICATION_DB_CONNECTION_STRING");
if (string.IsNullOrWhiteSpace(notificationConnectionString) && builder.Configuration["Database:Host"] is { } databaseHost)
{
    // Quote individual values through Npgsql; passwords may contain ; or quotes.
    notificationConnectionString = new NpgsqlConnectionStringBuilder
    {
        Host = databaseHost,
        Database = builder.Configuration["Database:Name"] ?? throw new InvalidOperationException("Database name is required."),
        Username = builder.Configuration["Database:Username"] ?? throw new InvalidOperationException("Database user is required."),
        Password = builder.Configuration["Database:Password"] ?? throw new InvalidOperationException("Database password is required.")
    }.ConnectionString;
}
if (!string.IsNullOrWhiteSpace(notificationConnectionString))
{
    builder.Services.AddSingleton(NpgsqlDataSource.Create(notificationConnectionString));
    builder.Services.AddSingleton<NotificationRepository>();
    builder.Services.AddHostedService<NotificationDatabaseInitializer>();
}
else if (!builder.Environment.IsDevelopment() && !builder.Environment.IsEnvironment("Testing"))
{
    throw new InvalidOperationException("A Notification-owned database connection is required outside Development/Testing.");
}
builder.Services.AddSingleton(serviceProvider => new NotificationDeliveryRecorder(
    serviceProvider.GetRequiredService<NotificationStore>(),
    serviceProvider.GetService<NotificationRepository>()));
builder.Services.AddHostedService<Worker>();

var host = builder.Build();
host.Run();
