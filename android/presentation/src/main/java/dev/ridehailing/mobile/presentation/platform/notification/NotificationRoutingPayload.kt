package dev.ridehailing.mobile.presentation.platform.notification

/**
 * Minimal routing hint parsed from an untrusted notification data payload
 * (D-W08-03, docs/05D §2.9, docs/02 §9.1).
 *
 * The hint carries routing identity only. It never carries business authority,
 * current Trip/Driver state, assignment, payment outcome or Pickup PIN.
 */
@ConsistentCopyVisibility
data class NotificationRoutingHint internal constructor(
    val eventType: String,
    val resourceType: String,
    val resourceId: String,
    val notificationId: String? = null
)

enum class NotificationPayloadField {
    EVENT_TYPE,
    RESOURCE_TYPE,
    RESOURCE_ID,
    NOTIFICATION_ID
}

enum class NotificationPayloadRejection {
    MISSING,
    BLANK,
    MALFORMED
}

sealed interface NotificationRoutingParseResult {
    data class Accepted(val hint: NotificationRoutingHint) : NotificationRoutingParseResult
    data class Rejected(
        val field: NotificationPayloadField,
        val reason: NotificationPayloadRejection
    ) : NotificationRoutingParseResult
}

/**
 * Pure untrusted-input parser. Keeps event/resource categories opaque; no
 * canonical enum values are invented here. Rejections carry only field/reason,
 * never the raw payload.
 */
object NotificationRoutingPayloadParser {
    const val MAX_FIELD_LENGTH: Int = 128

    /**
     * Bounded opaque token. Resource IDs and categories are identities, not
     * free-form text: no whitespace, path separators, query/fragment markers,
     * quotes or control characters, and the first character must be
     * alphanumeric (so "."/".." can never be a resource identity). Values are
     * trimmed before validation and the normalized value is what callers may
     * route with.
     */
    private val SAFE_TOKEN = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]*$")

    fun parse(data: Map<String, String>): NotificationRoutingParseResult {
        val eventType = required(data, "eventType", NotificationPayloadField.EVENT_TYPE)
        eventType.rejection?.let { return it }
        val resourceType = required(data, "resourceType", NotificationPayloadField.RESOURCE_TYPE)
        resourceType.rejection?.let { return it }
        val resourceId = required(data, "resourceId", NotificationPayloadField.RESOURCE_ID)
        resourceId.rejection?.let { return it }
        val notificationId = optional(data, "notificationId", NotificationPayloadField.NOTIFICATION_ID)
        notificationId.rejection?.let { return it }

        return NotificationRoutingParseResult.Accepted(
            NotificationRoutingHint(
                eventType = eventType.value!!,
                resourceType = resourceType.value!!,
                resourceId = resourceId.value!!,
                notificationId = notificationId.value
            )
        )
    }

    private data class FieldResult(
        val value: String?,
        val rejection: NotificationRoutingParseResult.Rejected?
    )

    private fun required(
        data: Map<String, String>,
        key: String,
        field: NotificationPayloadField
    ): FieldResult {
        if (!data.containsKey(key)) {
            return FieldResult(
                value = null,
                rejection = NotificationRoutingParseResult.Rejected(
                    field = field,
                    reason = NotificationPayloadRejection.MISSING
                )
            )
        }
        return validate(data[key], field)
    }

    private fun optional(
        data: Map<String, String>,
        key: String,
        field: NotificationPayloadField
    ): FieldResult {
        if (!data.containsKey(key)) return FieldResult(value = null, rejection = null)
        return validate(data[key], field)
    }

    private fun validate(raw: String?, field: NotificationPayloadField): FieldResult {
        val normalized = raw?.trim()
        if (normalized.isNullOrEmpty()) {
            return FieldResult(
                value = null,
                rejection = NotificationRoutingParseResult.Rejected(
                    field = field,
                    reason = NotificationPayloadRejection.BLANK
                )
            )
        }
        if (normalized.length > MAX_FIELD_LENGTH || !SAFE_TOKEN.matches(normalized)) {
            return FieldResult(
                value = null,
                rejection = NotificationRoutingParseResult.Rejected(
                    field = field,
                    reason = NotificationPayloadRejection.MALFORMED
                )
            )
        }
        return FieldResult(value = normalized, rejection = null)
    }
}
