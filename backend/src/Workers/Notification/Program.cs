using Npgsql;
using Notification;

var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddSingleton<NotificationStore>();
var notificationConnectionString = builder.Configuration.GetConnectionString("Notification")
    ?? Environment.GetEnvironmentVariable("NOTIFICATION_DB_CONNECTION_STRING");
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
