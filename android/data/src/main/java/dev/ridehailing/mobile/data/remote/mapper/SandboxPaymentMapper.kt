package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.SandboxPaymentDto
import dev.ridehailing.mobile.domain.trip.SandboxPayment
import dev.ridehailing.mobile.domain.trip.SandboxPaymentStatus
import java.util.Locale

/**
 * Pure wire-to-domain mapping for the internal mock PSP (sandbox) session.
 *
 * Unknown/future status strings map to [SandboxPaymentStatus.UNKNOWN], never
 * to PAID: a missing or unrecognized answer must never invent a paid state.
 */
object SandboxPaymentMapper {
    fun toDomain(dto: SandboxPaymentDto): SandboxPayment = SandboxPayment(
        sessionId = dto.sessionId,
        status = toStatus(dto.status),
        amountMinor = dto.amountMinor,
        currency = dto.currency,
        expiresAt = dto.expiresAt,
        checkoutUrl = dto.checkoutUrl,
        paidAt = dto.paidAt
    )

    fun toStatus(raw: String): SandboxPaymentStatus =
        when (raw.trim().uppercase(Locale.US)) {
            "NONE" -> SandboxPaymentStatus.NONE
            "PENDING" -> SandboxPaymentStatus.PENDING
            "PAID" -> SandboxPaymentStatus.PAID
            "CANCELLED" -> SandboxPaymentStatus.CANCELLED
            "EXPIRED" -> SandboxPaymentStatus.EXPIRED
            else -> SandboxPaymentStatus.UNKNOWN
        }
}
