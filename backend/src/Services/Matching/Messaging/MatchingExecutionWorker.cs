using Matching.Application;

namespace Matching.Messaging;

/// <summary>
/// Restart-safe driver for durable progressive rounds. Recovery is a scan of
/// Matching-owned state; every operation it invokes is itself fenced, so a
/// crash at any point resumes the same identities instead of starting a new
/// logical attempt.
/// </summary>
public sealed class MatchingExecutionWorker(IServiceScopeFactory scopes, MatchingOrdinaryOptions options,
    ILogger<MatchingExecutionWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromMilliseconds(options.PollMilliseconds));
        MatchingScanCursor? cursor = null;
        do
        {
            try
            {
                using var scope = scopes.CreateScope();
                var workflow = scope.ServiceProvider.GetRequiredService<ProgressiveMatchingService>();
                var runner = scope.ServiceProvider.GetRequiredService<MatchingWorkflowRunner>();
                var page = await workflow.ListRecoverablePageAsync(cursor, options.BatchSize, stoppingToken);
                cursor = page.Next;
                foreach (var round in page.Rounds)
                {
                    try
                    {
                        var outcome = await runner.RunOnceAsync(round.TripId, round.MatchingRound, stoppingToken);
                        if (outcome.Kind == MatchingPassKind.Faulted)
                            logger.LogError("Matching round {TripId}/{Round} requires review: {Reason}.",
                                round.TripId, round.MatchingRound, outcome.Reason);
                    }
                    catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
                    catch (Exception ex)
                    {
                        logger.LogWarning(ex, "Matching round {TripId}/{Round} pass failed; state retained.",
                            round.TripId, round.MatchingRound);
                    }
                }
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) { return; }
            catch (Exception ex)
            {
                logger.LogWarning(ex, "Matching recovery scan failed; state retained.");
            }
        } while (await timer.WaitForNextTickAsync(stoppingToken));
    }
}
