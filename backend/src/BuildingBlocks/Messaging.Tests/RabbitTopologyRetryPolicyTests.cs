using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using RabbitMQ.Client;
using RabbitMQ.Client.Exceptions;
using RideHailing.Messaging;
using Testcontainers.RabbitMq;

namespace Messaging.Tests;

/// <summary>
/// The configured RetryPolicy must reach the
/// broker-declared retry-queue TTL (not only RetryPolicy.Default), the delay
/// must be honoured by a real broker redrive, and an incompatible
/// redeclaration must fail loudly (PRECONDITION_FAILED) without losing the
/// in-flight retry backlog. Every case runs against a real RabbitMQ broker.
/// </summary>
public sealed class RabbitTopologyRetryPolicyTests
{
    private static readonly string PaymentQueue = RabbitTopologyV1.Queues[0].Name;
    private static readonly string NotificationQueue = RabbitTopologyV1.Queues[1].Name;

    /// <summary>Management-API client for the running RabbitMQ management plugin.</summary>
    private static HttpClient ManagementHttpClient(string host, int port, string amqpConnectionString)
    {
        var client = new HttpClient { BaseAddress = new Uri($"http://{host}:{port}") };
        // The module configures one account for both AMQP and management API.
        var userInfo = new Uri(amqpConnectionString).UserInfo;
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue(
            "Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes(userInfo)));
        return client;
    }

    /// <summary>Management-API view of one queue's declared arguments.</summary>
    private static async Task<Dictionary<string, JsonElement>> QueueArgumentsAsync(
        HttpClient http, string queue, CancellationToken cancellationToken)
    {
        using var response = await http.GetAsync($"/api/queues/%2F/{Uri.EscapeDataString(queue)}", cancellationToken);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        await using var stream = await response.Content.ReadAsStreamAsync(cancellationToken);
        using var document = await JsonDocument.ParseAsync(stream, cancellationToken: cancellationToken);
        var root = document.RootElement.Clone();
        Assert.True(root.GetProperty("durable").GetBoolean());
        Assert.False(root.GetProperty("auto_delete").GetBoolean());
        return root.GetProperty("arguments").EnumerateObject()
            .ToDictionary(static property => property.Name, static property => property.Value);
    }

    private sealed record DeclaredRetryQueue(int Ttl, string QueueType, string DeadLetterRoutingKey)
    {
        public static DeclaredRetryQueue From(Dictionary<string, JsonElement> arguments)
        {
            var queueType = arguments.TryGetValue("x-queue-type", out var type) ? type.GetString() : null;
            Assert.True(queueType is "quorum" or "classic", "Retry queue must be durable by queue type.");
            Assert.True(arguments.ContainsKey("x-dead-letter-exchange"), "Retry redrive must use dead-letter routing.");
            return new DeclaredRetryQueue(
                arguments["x-message-ttl"].GetInt32(),
                queueType ?? "",
                arguments["x-dead-letter-routing-key"].GetString() ?? "");
        }
    }

    private static async Task<BasicGetResult?> PollAsync(IChannel channel, string queue, TimeSpan timeout)
    {
        using var cts = new CancellationTokenSource(timeout);
        try
        {
            while (true)
            {
                var result = await channel.BasicGetAsync(queue, false, cts.Token);
                if (result is not null) return result;
                await Task.Delay(50, cts.Token);
            }
        }
        catch (OperationCanceledException) when (cts.IsCancellationRequested) { }
        return null;
    }

    [Fact]
    public async Task Default_topology_declares_the_default_retry_ttl()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").WithPortBinding(15672, true).Build();
        await broker.StartAsync();
        using var http = ManagementHttpClient(broker.Hostname, broker.GetMappedPublicPort(15672), broker.GetConnectionString());
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));

        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        // Compile and exercise the original positional CancellationToken overload.
        await RabbitTopologyV1.DeclareAsync(channel, timeout.Token);

        var paymentRetry = DeclaredRetryQueue.From(await QueueArgumentsAsync(http, PaymentQueue + ".retry", timeout.Token));
        var notificationRetry = DeclaredRetryQueue.From(await QueueArgumentsAsync(http, NotificationQueue + ".retry", timeout.Token));
        Assert.Equal(RetryPolicy.Default.DelayMilliseconds, paymentRetry.Ttl);
        Assert.Equal(RetryPolicy.Default.DelayMilliseconds, notificationRetry.Ttl);
        Assert.Equal(PaymentQueue, paymentRetry.DeadLetterRoutingKey);
        Assert.Equal(NotificationQueue, notificationRetry.DeadLetterRoutingKey);
    }

    [Fact]
    public async Task Configured_retry_delay_replaces_the_default_in_broker_topology()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").WithPortBinding(15672, true).Build();
        await broker.StartAsync();
        using var http = ManagementHttpClient(broker.Hostname, broker.GetMappedPublicPort(15672), broker.GetConnectionString());
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        var configured = new RetryPolicy(MaxAttempts: 5, DelayMilliseconds: 1234, Prefetch: 8);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));

        await RabbitTopologyV1.DeclareAsync(channel, configured);

        var paymentRetry = await QueueArgumentsAsync(http, PaymentQueue + ".retry", timeout.Token);
        var notificationRetry = await QueueArgumentsAsync(http, NotificationQueue + ".retry", timeout.Token);
        Assert.Equal(1234, paymentRetry["x-message-ttl"].GetInt32());
        Assert.Equal(1234, notificationRetry["x-message-ttl"].GetInt32());
        // Critical-queue retention conventions are untouched by the TTL change.
        Assert.Equal("at-least-once", paymentRetry["x-dead-letter-strategy"].GetString());
        Assert.Equal("reject-publish", paymentRetry["x-overflow"].GetString());
        Assert.Equal("quorum", paymentRetry["x-queue-type"].GetString());
        // Same-policy declaration remains idempotent against the real broker.
        await RabbitTopologyV1.DeclareAsync(channel, configured);
    }

    [Fact]
    public async Task Configured_router_applies_broker_delay_routing_and_attempt_budget_together()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").WithPortBinding(15672, true).Build();
        await broker.StartAsync();
        using var http = ManagementHttpClient(broker.Hostname, broker.GetMappedPublicPort(15672), broker.GetConnectionString());
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));

        var configured = new RetryPolicy(MaxAttempts: 2, DelayMilliseconds: 750);
        await using var router = await FailureRouter.CreateAsync(connection, configured, timeout.Token);
        var declared = DeclaredRetryQueue.From(await QueueArgumentsAsync(http, NotificationQueue + ".retry", timeout.Token));
        Assert.Equal(750, declared.Ttl);
        Assert.Equal(NotificationQueue, declared.DeadLetterRoutingKey);
        Assert.Equal(750, DeclaredRetryQueue.From(
            await QueueArgumentsAsync(http, PaymentQueue + ".retry", timeout.Token)).Ttl);

        // Use the declared exchange binding, then real failure transfer and ACKs.
        await channel.BasicPublishAsync(RabbitTopologyV1.CommandsExchange, "payment.authorize", true,
            new BasicProperties { Persistent = true, MessageId = "configured-ttl" }, new byte[] { 1 });
        var first = await PollAsync(channel, PaymentQueue, TimeSpan.FromSeconds(20));
        Assert.NotNull(first);
        var now = DateTimeOffset.UtcNow;
        var published = Stopwatch.StartNew();
        Assert.Equal(FailureAction.Retry, await router.TransferAsync(PaymentQueue, first!.Body,
            first.BasicProperties, new("configured-ttl", "AuthorizePayment", 1, "flow", 1,
                FailureClass.TransientDependency, now, now), timeout.Token));
        await channel.BasicAckAsync(first.DeliveryTag, false);
        var redriven = await PollAsync(channel, PaymentQueue, TimeSpan.FromSeconds(20));
        Assert.NotNull(redriven);
        Assert.Equal("configured-ttl", redriven!.BasicProperties.MessageId);
        Assert.Equal(2, FailureRouter.Attempt(redriven.BasicProperties));
        Assert.True(published.Elapsed >= TimeSpan.FromMilliseconds(600),
            "The message must not be delivered faster than the configured retry delay.");
        Assert.Equal(FailureAction.DeadLetter, await router.TransferAsync(PaymentQueue, redriven.Body,
            redriven.BasicProperties, new("configured-ttl", "AuthorizePayment", 1, "flow", 2,
                FailureClass.TransientDependency, now, now), timeout.Token));
        await channel.BasicAckAsync(redriven.DeliveryTag, false);
        var dead = await PollAsync(channel, PaymentQueue + ".dead", TimeSpan.FromSeconds(20));
        Assert.NotNull(dead);
        Assert.Equal("configured-ttl", dead!.BasicProperties.MessageId);
        Assert.Equal(2, FailureRouter.Attempt(dead.BasicProperties));
        await channel.BasicAckAsync(dead.DeliveryTag, false);
        Assert.Null(await channel.BasicGetAsync(PaymentQueue, false));
        Assert.Equal(0u, (await channel.QueueDeclarePassiveAsync(PaymentQueue + ".retry")).MessageCount);
    }

    [Fact]
    public async Task Incompatible_retry_ttl_redeclare_is_rejected_without_message_loss()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").WithPortBinding(15672, true).Build();
        await broker.StartAsync();
        using var http = ManagementHttpClient(broker.Hostname, broker.GetMappedPublicPort(15672), broker.GetConnectionString());
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        await RabbitTopologyV1.DeclareAsync(channel, RetryPolicy.Default);
        // Preload the live retry backlog so a destructive migration would lose data.
        await channel.BasicPublishAsync("", PaymentQueue + ".retry", true,
            new BasicProperties { Persistent = true, MessageId = "retained" }, new byte[] { 1 });

        // The broker must refuse the incompatible redeclaration instead of
        // silently re-TTLing or deleting the live queue (no data loss).
        var rejection = await Assert.ThrowsAnyAsync<Exception>(() =>
            RabbitTopologyV1.DeclareAsync(channel, new RetryPolicy(MaxAttempts: 3, DelayMilliseconds: 9876)));
        var shutdown = (rejection as OperationInterruptedException)?.ShutdownReason;
        Assert.NotNull(shutdown);
        Assert.Equal(406, shutdown!.ReplyCode);
        Assert.Contains("PRECONDITION_FAILED", shutdown.ReplyText);

        // The live queue keeps its original arguments; the backlog is intact.
        Assert.Equal(RetryPolicy.Default.DelayMilliseconds,
            DeclaredRetryQueue.From(await QueueArgumentsAsync(http, PaymentQueue + ".retry", timeout.Token)).Ttl);

        // The broker may have closed the channel behind the failed declare.
        await using var recoveryChannel = await connection.CreateChannelAsync(new CreateChannelOptions(true, true));
        var redriven = await PollAsync(recoveryChannel, PaymentQueue, TimeSpan.FromSeconds(15));
        Assert.NotNull(redriven);
        Assert.Equal("retained", redriven!.BasicProperties.MessageId);
        Assert.Equal(new byte[] { 1 }, redriven.Body.ToArray());
        await recoveryChannel.BasicAckAsync(redriven.DeliveryTag, false);
    }

    [Fact]
    public async Task Empty_retry_queue_also_rejects_changed_delay_and_router_startup_keeps_original_topology()
    {
        await using var broker = new RabbitMqBuilder("rabbitmq:4.3.6-management").Build();
        await broker.StartAsync();
        await using var connection = await new ConnectionFactory { Uri = new Uri(broker.GetConnectionString()) }.CreateConnectionAsync();
        await using var channel = await connection.CreateChannelAsync();
        await RabbitTopologyV1.DeclareAsync(channel);
        Assert.Equal(0u, (await channel.QueueDeclarePassiveAsync(PaymentQueue + ".retry")).MessageCount);

        var rejection = await Assert.ThrowsAsync<OperationInterruptedException>(async () =>
        {
            await using var unexpected = await FailureRouter.CreateAsync(connection, new RetryPolicy(3, 9876));
        });
        Assert.Equal(406, rejection.ShutdownReason!.ReplyCode);
        // A failed startup owns only its new publisher channel; the caller's
        // channel survives, and the original queue can still be redeclared.
        Assert.True(channel.IsOpen);
        await RabbitTopologyV1.DeclareAsync(channel);
    }
}
