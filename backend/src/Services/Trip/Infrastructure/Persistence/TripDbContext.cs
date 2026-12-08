using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Trip.Infrastructure.Persistence;

// Trip-owned persistence boundary. Owns ONLY Trip schema inside trip_db:
// Trip aggregates and their local recovery/outbox state; no foreign service tables.
// Cross-service writes are forbidden (docs/01 §2.4); other services are
// reached through explicit contracts, never through this context.
public sealed class TripDbContext : DbContext
{
    public const string ConnectionStringName = "TripDatabase";

    public TripDbContext(DbContextOptions<TripDbContext> options)
        : base(options)
    {
    }

    public DbSet<TripRecord> Trips => Set<TripRecord>();

    public DbSet<RideCreateKey> RideCreateKeys => Set<RideCreateKey>();

    public DbSet<TripMessageReceipt> MessageReceipts => Set<TripMessageReceipt>();

    public DbSet<TripCleanupIntent> CleanupIntents => Set<TripCleanupIntent>();

    public DbSet<TripSaga> Sagas => Set<TripSaga>();
    public DbSet<TripDriverOperation> DriverOperations => Set<TripDriverOperation>();
    public string? IntegrationCorrelationId { get; set; }
    public string? IntegrationCausationId { get; set; }

    public DbSet<TripOutboxMessage> Outbox => Set<TripOutboxMessage>();

    // One durable authorization per Trip: W11 permits at most one rescue cycle.
    public DbSet<TripReplacementAdmission> ReplacementAdmissions => Set<TripReplacementAdmission>();

    // W12 current-assignment pickup challenges (history retained; one current
    // pointer on trips).
    public DbSet<TripPickupChallenge> PickupChallenges => Set<TripPickupChallenge>();

    // Optional CreateRide quote redemption. Advisory only; never a price lock.
    public DbSet<TripQuote> Quotes => Set<TripQuote>();

    // At most one Rider rating per Trip.
    public DbSet<TripRating> Ratings => Set<TripRating>();

    // Rider intents to create a Trip later. Dispatched by the opt-in
    // Scheduling worker; never a second Trip state machine.
    public DbSet<ScheduledRideRecord> ScheduledRides => Set<ScheduledRideRecord>();

    // Driver-attested cash collection fact: at most one row per Trip, ever
    // (canonical financial contract §c.1). Read surfaces re-derive CASH money
    // truth from this row; nothing mutates it after commit.
    public DbSet<TripCashCollection> CashCollections => Set<TripCashCollection>();

    // Internal mock PSP checkout attempts. Trip-owned demo state only; the
    // authoritative money fact remains trips.online_paid_at.
    public DbSet<SandboxPaymentSession> SandboxPaymentSessions => Set<SandboxPaymentSession>();

    internal IQueryable<TripCashCollection> CurrentCashCollections() =>
        from collection in CashCollections.AsNoTracking()
        join trip in Trips on collection.TripId equals trip.TripId
        where trip.State == "COMPLETED" && trip.PaymentMethod == "CASH" &&
            collection.MatchingRound == trip.MatchingRound &&
            collection.ReservationId == trip.ReservationId &&
            collection.DriverId == trip.AssignedDriverId
        select collection;

    // One Trip-owned membership row per authenticated Rider subject.
    public DbSet<RiderMembership> Memberships => Set<RiderMembership>();

    // Append-only rider <-> assigned-driver text chat, scoped to one Trip.
    public DbSet<TripChatMessage> ChatMessages => Set<TripChatMessage>();

    // One monotonic read cursor per chat participant (Rider or assigned Driver).
    public DbSet<TripChatRead> ChatReads => Set<TripChatRead>();

    // Stage durable invalidation intents before EF opens its atomic SaveChanges
    // transaction (or inside the caller's larger transaction). No network IO here.
    private void StageTripIntents()
    {
        ChangeTracker.DetectChanges();
        foreach (var entry in ChangeTracker.Entries<TripRecord>().ToArray())
        {
            var row = entry.Entity;
            if (row.Version < 1 || !(entry.State == EntityState.Added ||
                entry.State == EntityState.Modified && entry.Property(x => x.Version).IsModified)) continue;
            var id = TripOutboxMessage.Identity(row.TripId, $"notify/{row.Version}");
            if (Outbox.Local.Any(x => x.MessageId == id)) continue;
            Outbox.Add(TripOutboxMessage.Create(row.TripId, row.Version, "NotificationRequested",
                $"notify/{row.Version}", "notification.requested", new
                {
                    NotificationId = id, AccountId = row.RiderId, ResourceType = "Trip",
                    ResourceId = row.TripId.ToString("D"), EventType = "TripChanged"
                }, row.UpdatedAt, IntegrationCorrelationId, IntegrationCausationId));
        }
    }

    public override Task<int> SaveChangesAsync(bool acceptAllChangesOnSuccess, CancellationToken cancellationToken = default)
    {
        StageTripIntents();
        return base.SaveChangesAsync(acceptAllChangesOnSuccess, cancellationToken);
    }
    public override int SaveChanges(bool acceptAllChangesOnSuccess)
    {
        StageTripIntents();
        return base.SaveChanges(acceptAllChangesOnSuccess);
    }

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<TripDriverOperation>(e =>
        {
            e.ToTable("trip_driver_operations");
            e.HasKey(x => new { x.Kind, x.OperationId });
            e.Property(x => x.DriverId).HasMaxLength(128);
            e.Property(x => x.Kind).HasMaxLength(16);
            e.Property(x => x.Status).HasMaxLength(16);
            e.Property(x => x.LastOutcome).HasMaxLength(32);
            e.HasIndex(x => new { x.TripId, x.Kind, x.ReservationId }).IsUnique();
            e.HasIndex(x => new { x.Status, x.NextAttemptAt });
            e.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId).OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripSaga>(entity =>
        {
            entity.ToTable("trip_sagas");
            entity.HasKey(x => x.SagaId);
            // Ride Rescue opens a newer matching round on the same Trip while the
            // superseded round may still be settling release/void compensation.
            // Saga lineage is therefore per (TripId, MatchingRound), not per Trip.
            entity.HasIndex(x => new { x.TripId, x.MatchingRound }).IsUnique();
            entity.Property(x => x.StepVersion).IsConcurrencyToken();
            entity.Property(x => x.PendingOperationKey).HasMaxLength(128);
            entity.HasIndex(x => new { x.Status, x.DeadlineAt });
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId).OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripOutboxMessage>(entity =>
        {
            entity.ToTable("trip_outbox");
            entity.HasKey(x => x.MessageId);
            entity.Property(x => x.Payload).HasColumnType("jsonb");
            entity.Property(x => x.Headers).HasColumnType("jsonb");
            entity.Property(x => x.Status).HasMaxLength(16);
            entity.Property(x => x.LastError).HasMaxLength(64);
            entity.HasIndex(x => new { x.Status, x.NextAttemptAt, x.OccurredAt });
            entity.HasIndex(x => new { x.AggregateId, x.AggregateVersion });
        });
        modelBuilder.Entity<TripReplacementAdmission>(entity =>
        {
            entity.ToTable("trip_replacement_admissions");
            entity.HasKey(x => x.TripId);
            entity.Property(x => x.DriverId).IsRequired().HasMaxLength(128);
            entity.Property(x => x.RevokedReason).HasMaxLength(64);
            entity.HasIndex(x => x.ReservationId).IsUnique();
            entity.HasIndex(x => x.SourceOperationId).IsUnique();
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripPickupChallenge>(entity =>
        {
            entity.ToTable("trip_pickup_challenges");
            entity.HasKey(x => x.ChallengeId);
            entity.Property(x => x.ChallengeId).HasColumnName("challenge_id");
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            entity.Property(x => x.MatchingRound).HasColumnName("matching_round");
            entity.Property(x => x.ReservationId).HasColumnName("reservation_id");
            entity.Property(x => x.DriverId).HasColumnName("driver_id").IsRequired().HasMaxLength(128);
            entity.Property(x => x.PinProtected).HasColumnName("pin_protected").IsRequired();
            entity.Property(x => x.State).HasColumnName("state").IsRequired().HasMaxLength(16);
            entity.Property(x => x.FailedAttempts).HasColumnName("failed_attempts");
            entity.Property(x => x.WindowStartedAt).HasColumnName("window_started_at");
            entity.Property(x => x.LockedUntil).HasColumnName("locked_until");
            entity.Property(x => x.ExpiresAt).HasColumnName("expires_at");
            entity.Property(x => x.VerifiedAt).HasColumnName("verified_at");
            entity.Property(x => x.RevokedAt).HasColumnName("revoked_at");
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            entity.HasIndex(x => new { x.TripId, x.MatchingRound, x.ReservationId });
            // At most one current challenge per Trip. History rows remain.
            entity.HasIndex(x => x.TripId)
                .HasDatabaseName("ux_trip_pickup_challenges_current")
                .IsUnique()
                .HasFilter("state IN ('ACTIVE', 'VERIFIED')");
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripQuote>(entity =>
        {
            entity.ToTable("trip_quotes");
            entity.HasKey(x => x.QuoteId);
            entity.Property(x => x.RiderId).IsRequired().HasMaxLength(128);
            entity.Property(x => x.ServiceTier).IsRequired().HasMaxLength(16);
            entity.Property(x => x.PaymentMethod).IsRequired().HasMaxLength(16);
            entity.Property(x => x.FareCurrency).IsRequired().HasMaxLength(8);
            entity.Property(x => x.FarePriceVersion).IsRequired().HasMaxLength(32);
            entity.HasIndex(x => new { x.RiderId, x.ExpiresAt });
            entity.Property(x => x.DistanceSource).HasMaxLength(16);
            entity.Property(x => x.RouteHash).HasMaxLength(64);
            entity.Property(x => x.TaxMode).HasMaxLength(16);
            entity.Property(x => x.PromoCode).HasMaxLength(32);
            entity.Property(x => x.MembershipTier).HasMaxLength(16);
            // Ordered intermediate stops priced into this quote (jsonb, NULL
            // for pre-multi-stop rows).
            entity.Property(x => x.Stops).HasColumnType("jsonb");
        });
        modelBuilder.Entity<RiderMembership>(entity =>
        {
            entity.ToTable("rider_memberships");
            entity.HasKey(x => x.RiderId);
            entity.Property(x => x.RiderId).IsRequired().HasMaxLength(128);
            entity.Property(x => x.Tier).IsRequired().HasMaxLength(16);
            entity.Property(x => x.OverrideReason).HasMaxLength(64);
            entity.HasIndex(x => x.Tier);
        });
        modelBuilder.Entity<TripRating>(entity =>
        {
            entity.ToTable("trip_ratings");
            entity.HasKey(x => x.TripId);
            entity.Property(x => x.RiderId).IsRequired().HasMaxLength(128);
            entity.Property(x => x.DriverId).IsRequired().HasMaxLength(128);
            entity.Property(x => x.Stars);
            entity.Property(x => x.TipMinor);
            entity.Property(x => x.CreatedAt);
            entity.HasIndex(x => new { x.DriverId, x.CreatedAt });
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripChatMessage>(entity =>
        {
            entity.ToTable("trip_chat_messages");
            entity.HasKey(x => x.MessageId);
            entity.Property(x => x.MessageId).HasColumnName("id");
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            entity.Property(x => x.SenderId).HasColumnName("sender_id").IsRequired();
            entity.Property(x => x.SenderRole).HasColumnName("sender_role").IsRequired();
            entity.Property(x => x.Body).HasColumnName("body").IsRequired().HasMaxLength(500);
            entity.Property(x => x.ClientMessageId).HasColumnName("client_message_id").HasMaxLength(64);
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            // Chat polling is always "this Trip, oldest first, after cursor".
            entity.HasIndex(x => new { x.TripId, x.CreatedAt, x.MessageId })
                .HasDatabaseName("ix_trip_chat_messages_trip_created");
            // Retry-safe sends: a sender may reuse a key only for the same body.
            entity.HasIndex(x => new { x.TripId, x.SenderId, x.ClientMessageId })
                .HasDatabaseName("ux_trip_chat_messages_client_key")
                .IsUnique()
                .HasFilter("client_message_id IS NOT NULL");
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<ScheduledRideRecord>(entity =>
        {
            entity.ToTable("scheduled_rides", table => table.HasCheckConstraint(
                "ck_scheduled_rides_status",
                "status IN ('PENDING', 'DISPATCHED', 'CANCELLED', 'FAILED')"));
            entity.HasKey(x => x.ScheduledRideId);
            entity.Property(x => x.ScheduledRideId).HasColumnName("id");
            entity.Property(x => x.RiderId).HasColumnName("rider_id").IsRequired().HasMaxLength(128);
            entity.Property(x => x.IdempotencyKey).HasColumnName("idempotency_key").HasMaxLength(128);
            entity.Property(x => x.PickupLatitude).HasColumnName("pickup_latitude");
            entity.Property(x => x.PickupLongitude).HasColumnName("pickup_longitude");
            entity.Property(x => x.DropoffLatitude).HasColumnName("dropoff_latitude");
            entity.Property(x => x.DropoffLongitude).HasColumnName("dropoff_longitude");
            entity.Property(x => x.Stops).HasColumnName("stops").HasColumnType("jsonb");
            entity.Property(x => x.ServiceTier).HasColumnName("service_tier").IsRequired().HasMaxLength(16);
            entity.Property(x => x.PaymentMethod).HasColumnName("payment_method").IsRequired().HasMaxLength(16);
            entity.Property(x => x.PromoCode).HasColumnName("promo_code").HasMaxLength(32);
            entity.Property(x => x.ScheduledAt).HasColumnName("scheduled_at");
            entity.Property(x => x.Status).HasColumnName("status").IsRequired().HasMaxLength(16);
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            entity.Property(x => x.Attempts).HasColumnName("attempts").HasDefaultValue(0);
            entity.Property(x => x.LastError).HasColumnName("last_error").HasMaxLength(512);
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            // Worker claim index: status + due time, oldest due first.
            entity.HasIndex(x => new { x.Status, x.ScheduledAt })
                .HasDatabaseName("ix_scheduled_rides_status_scheduled");
            // Rider list index: newest first within the two live statuses.
            entity.HasIndex(x => new { x.RiderId, x.Status, x.CreatedAt })
                .HasDatabaseName("ix_scheduled_rides_rider_status_created");
            // Optional client retry identity, scoped to the authenticated Rider.
            entity.HasIndex(x => new { x.RiderId, x.IdempotencyKey })
                .HasDatabaseName("ux_scheduled_rides_rider_idempotency")
                .IsUnique()
                .HasFilter("idempotency_key IS NOT NULL");
        });
        modelBuilder.Entity<TripChatRead>(entity =>
        {
            entity.ToTable("trip_chat_reads");
            entity.HasKey(x => new { x.TripId, x.ParticipantRole, x.ParticipantId });
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            entity.Property(x => x.ParticipantRole).HasColumnName("participant_role").IsRequired();
            entity.Property(x => x.ParticipantId).HasColumnName("participant_id").IsRequired();
            entity.Property(x => x.LastReadMessageId).HasColumnName("last_read_message_id");
            entity.Property(x => x.LastReadAt).HasColumnName("last_read_at");
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripMessageReceipt>(entity =>
        {
            entity.ToTable("trip_message_receipts");
            entity.HasKey(r => r.MessageId);
            entity.Property(r => r.SourceAggregateId).HasMaxLength(256);
            entity.HasIndex(r => new { r.TripId, r.SourceAggregateId, r.SourceVersion });
            entity.Property(r => r.Fingerprint).HasMaxLength(64);
            entity.Property(r => r.MessageType).HasMaxLength(128);
            entity.Property(r => r.Outcome).HasMaxLength(32);
            entity.HasIndex(r => new { r.TripId, r.Outcome });
        });
        modelBuilder.Entity<TripCleanupIntent>(entity =>
        {
            entity.ToTable("trip_cleanup_intents");
            entity.HasKey(r => new { r.TripId, r.Kind, r.Identity });
            entity.Property(r => r.Kind).HasMaxLength(32);
            entity.Property(r => r.Identity).HasMaxLength(128);
            entity.Property(r => r.DriverId).HasMaxLength(128);
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(r => r.TripId).OnDelete(DeleteBehavior.Restrict);
            // Execution columns are owned by the cleanup executor only
            // (cancellation inserts rows inside its own transaction).
            entity.Property(r => r.ExecutorState).HasConversion<int>();
            entity.Property(r => r.ClaimedBy).HasMaxLength(128);
            entity.Property(r => r.LastError).HasMaxLength(512);
            entity.Property(r => r.CompletedUtc).HasColumnName("CompletedUtc");
        });
        modelBuilder.Entity<TripCashCollection>(entity =>
        {
            entity.ToTable("cash_collections", t => t.HasCheckConstraint(
                "ck_cash_collections_amount_nonnegative", "collected_amount_minor >= 0"));
            // One durable attestation per Trip: the first confirmation is the
            // immutable money fact (contract §c.1; correction paths are not
            // invented — OD-5). operation_id is unique so the same client
            // operation can only replay.
            entity.HasKey(x => x.TripId);
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            entity.Property(x => x.OperationId).HasColumnName("operation_id");
            entity.Property(x => x.ReservationId).HasColumnName("reservation_id");
            entity.Property(x => x.MatchingRound).HasColumnName("matching_round");
            entity.Property(x => x.DriverId).HasColumnName("driver_id").IsRequired().HasMaxLength(128);
            entity.Property(x => x.CollectedAmountMinor).HasColumnName("collected_amount_minor");
            entity.Property(x => x.Currency).HasColumnName("currency").IsRequired().HasMaxLength(8);
            entity.Property(x => x.CollectedAt).HasColumnName("collected_at");
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.HasIndex(x => x.OperationId).IsUnique();
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<SandboxPaymentSession>(entity =>
        {
            entity.ToTable("sandbox_payment_sessions", t => t.HasCheckConstraint(
                "ck_sandbox_payment_sessions_status",
                "status IN ('PENDING', 'PAID', 'CANCELLED', 'EXPIRED')"));
            entity.HasKey(x => x.SessionId);
            entity.Property(x => x.SessionId).HasColumnName("session_id");
            entity.Property(x => x.TripId).HasColumnName("trip_id");
            // The demo Rider subject is stored verbatim (text), matching the
            // identity used by the Trip row without imposing a new bound.
            entity.Property(x => x.RiderId).HasColumnName("rider_id").IsRequired();
            entity.Property(x => x.AmountMinor).HasColumnName("amount_minor");
            entity.Property(x => x.Currency).HasColumnName("currency").IsRequired().HasMaxLength(3);
            entity.Property(x => x.Status).HasColumnName("status").IsRequired().HasMaxLength(16);
            entity.Property(x => x.CreatedAt).HasColumnName("created_at");
            entity.Property(x => x.ExpiresAt).HasColumnName("expires_at");
            entity.Property(x => x.PaidAt).HasColumnName("paid_at");
            entity.HasIndex(x => x.TripId, "ix_sandbox_payment_sessions_trip_id");
            // One open checkout per Trip. Terminal rows leave the slot so a
            // cancelled/expired session can be replaced without deleting history.
            entity.HasIndex(x => x.TripId, "ux_sandbox_payment_sessions_trip_pending")
                .IsUnique()
                .HasFilter("status = 'PENDING'");
            entity.HasOne<TripRecord>().WithMany().HasForeignKey(x => x.TripId)
                .OnDelete(DeleteBehavior.Restrict);
        });
        modelBuilder.Entity<TripRecord>(entity =>
        {
            entity.ToTable("trips");
            entity.HasKey(r => r.TripId);
            entity.Property(r => r.TripId).HasColumnName("trip_id");
            entity.Property(r => r.RiderId).HasColumnName("rider_id").IsRequired().HasMaxLength(128);
            entity.Property(r => r.State).HasColumnName("state").IsRequired().HasMaxLength(32);
            entity.Property(r => r.MatchingRound).HasColumnName("matching_round");
            entity.Property(r => r.MatchingStage).HasMaxLength(2);
            entity.Property(r => r.MatchingStatus).HasMaxLength(16);
            entity.Property(r => r.Version).HasColumnName("version").IsConcurrencyToken();
            entity.Property(r => r.CreatedAt).HasColumnName("created_at");
            entity.Property(r => r.UpdatedAt).HasColumnName("updated_at");
            // Slice-1 authority columns: nullable migration bridge for W3 rows
            // (see TripRecord). Coordinates use double precision; money uses
            // bigint minor units; timestamps are timestamptz (UTC).
            entity.Property(r => r.PickupLatitude).HasColumnName("pickup_latitude");
            entity.Property(r => r.PickupLongitude).HasColumnName("pickup_longitude");
            entity.Property(r => r.DropoffLatitude).HasColumnName("dropoff_latitude");
            entity.Property(r => r.DropoffLongitude).HasColumnName("dropoff_longitude");
            // Ordered pickup -> stops -> dropoff. NULL for old/stopless rows.
            entity.Property(r => r.Stops).HasColumnName("stops").HasColumnType("jsonb");
            entity.Property(r => r.FareAmountMinor).HasColumnName("fare_amount_minor");
            entity.Property(r => r.FareCurrency).HasColumnName("fare_currency").HasMaxLength(8);
            entity.Property(r => r.FarePriceVersion).HasColumnName("fare_price_version").HasMaxLength(32);
            entity.Property(r => r.FareFrozenAt).HasColumnName("fare_frozen_at");
            entity.Property(r => r.FareDistanceMeters).HasColumnName("fare_distance_meters");
            entity.Property(r => r.FareDurationSeconds).HasColumnName("fare_duration_seconds");
            entity.Property(r => r.FareDistanceSource).HasColumnName("fare_distance_source").HasMaxLength(16);
            entity.Property(r => r.FareRouteHash).HasColumnName("fare_route_hash").HasMaxLength(64);
            entity.Property(r => r.FareBaseMinor).HasColumnName("fare_base_minor");
            entity.Property(r => r.FareDistanceMinor).HasColumnName("fare_distance_minor");
            entity.Property(r => r.FareTimeMinor).HasColumnName("fare_time_minor");
            entity.Property(r => r.FareBookingMinor).HasColumnName("fare_booking_minor");
            entity.Property(r => r.FareTollMinor).HasColumnName("fare_toll_minor");
            entity.Property(r => r.FareParkingMinor).HasColumnName("fare_parking_minor");
            entity.Property(r => r.FareWaitingMinor).HasColumnName("fare_waiting_minor");
            entity.Property(r => r.FareSubtotalMinor).HasColumnName("fare_subtotal_minor");
            entity.Property(r => r.FareMinFareAdjustmentMinor).HasColumnName("fare_min_adjustment_minor");
            entity.Property(r => r.FareSurgeMinor).HasColumnName("fare_surge_minor");
            entity.Property(r => r.FareSurgeBps).HasColumnName("fare_surge_bps");
            entity.Property(r => r.PromoCode).HasColumnName("promo_code").HasMaxLength(32);
            entity.Property(r => r.FarePromoDiscountMinor).HasColumnName("fare_promo_discount_minor");
            entity.Property(r => r.FareMembershipTier).HasColumnName("membership_tier").HasMaxLength(16);
            entity.Property(r => r.FareMembershipDiscountMinor)
                .HasColumnName("fare_membership_discount_minor");
            entity.Property(r => r.FareTaxMinor).HasColumnName("fare_tax_minor");
            entity.Property(r => r.FareTaxMode).HasColumnName("fare_tax_mode").HasMaxLength(16);
            entity.Property(r => r.FareCommissionMinor).HasColumnName("fare_commission_minor");
            entity.Property(r => r.FareDriverNetMinor).HasColumnName("fare_driver_net_minor");
            // W05 assignment/payment reference: nullable driver/reservation pair
            // (both null or both set), non-nullable authorization flag, nullable
            // operation key. No CHECK that would freeze future lifecycle vocabulary.
            entity.Property(r => r.AssignedDriverId).HasColumnName("assigned_driver_id").HasMaxLength(128);
            entity.Property(r => r.ReservationId).HasColumnName("reservation_id");
            entity.Property(r => r.IsPaymentAuthorized).HasColumnName("is_payment_authorized");
            entity.Property(r => r.PaymentOperationKey).HasColumnName("payment_operation_key").HasMaxLength(128);
            // W11 Ride Rescue lineage survives process death and redelivery.
            entity.Property(r => r.RescueCount).HasColumnName("rescue_count");
            entity.Property(r => r.PickupContextRevokedAt).HasColumnName("pickup_context_revoked_at");
            entity.Property(r => r.CurrentPickupChallengeId).HasColumnName("current_pickup_challenge_id");
            entity.Property(r => r.CancellationReason).HasColumnName("cancellation_reason").HasMaxLength(32);
            // Commercial contract. Non-null with legacy defaults: an existing
            // MOTORBIKE/CASH client sees exactly its old fare policy.
            entity.Property(r => r.ServiceTier).HasColumnName("service_tier").IsRequired().HasMaxLength(16)
                .HasDefaultValue("MOTORBIKE");
            entity.Property(r => r.PaymentMethod).HasColumnName("payment_method").IsRequired().HasMaxLength(16)
                .HasDefaultValue("CASH");
            entity.Property(r => r.ArrivedAt).HasColumnName("arrived_at");
            entity.Property(r => r.CompletedAt).HasColumnName("completed_at");
            // Cash-collected attestation. Both columns are null until the
            // assigned Driver confirms collection; the first timestamp is
            // immutable. Historical cash_collections rows are backfilled by
            // the migration so these columns stay the read-side truth.
            entity.Property(r => r.CashCollectedAt).HasColumnName("cash_collected_at");
            entity.Property(r => r.CashCollectedBy).HasColumnName("cash_collected_by");
            // Sandbox online-payment fact, set once by the signed PAID webhook.
            entity.Property(r => r.OnlinePaidAt).HasColumnName("online_paid_at");
            entity.Property(r => r.OnlinePaymentSessionId).HasColumnName("online_payment_session_id");

            // Slice-2 one-active-Rider defense (RHI-031): the database is the
            // final authority, not the application pre-check. A partial unique
            // index on rider_id covers every non-terminal state; terminal
            // COMPLETED/CANCELLED/MATCH_FAILED rows leave the slot. Unknown
            // future non-terminal states default to protected (NOT IN guard).
            entity.HasIndex(r => r.RiderId)
                .HasDatabaseName("ux_trips_rider_one_active")
                .IsUnique()
                .HasFilter("state NOT IN ('COMPLETED', 'CANCELLED', 'MATCH_FAILED')");
        });

        modelBuilder.Entity<RideCreateKey>(entity =>
        {
            entity.ToTable("ride_create_keys");
            // Mechanical uniqueness identity (IMPLEMENTATION DECISION):
            // authenticated RiderId + Idempotency-Key. Unrelated Riders never
            // collide; one Rider's logical operation is stable across retry.
            entity.HasKey(r => new { r.RiderId, r.IdempotencyKey });
            entity.Property(r => r.RiderId).HasColumnName("rider_id").IsRequired().HasMaxLength(128);
            entity.Property(r => r.IdempotencyKey).HasColumnName("idempotency_key").IsRequired().HasMaxLength(128);
            entity.Property(r => r.RequestFingerprint).HasColumnName("request_fingerprint").IsRequired().HasMaxLength(64);
            entity.Property(r => r.TripId).HasColumnName("trip_id");
            entity.Property(r => r.CreatedAt).HasColumnName("created_at");
            // One claim points to one canonical Trip; two keys never share a Trip.
            entity.HasIndex(r => r.TripId).HasDatabaseName("ux_ride_create_keys_trip").IsUnique();
        });
    }
}

// Design-time factory for reproducible `dotnet ef` migrations. The connection
// string is never opened during scaffolding (model building only); runtime
// configuration comes from ConnectionStrings:TripDatabase.
public sealed class TripDbContextFactory : IDesignTimeDbContextFactory<TripDbContext>
{
    public TripDbContext CreateDbContext(string[] args)
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql("Host=localhost;Database=trip_db;Username=trip_app;Password=design-time-only")
            .Options;

        return new TripDbContext(options);
    }
}
