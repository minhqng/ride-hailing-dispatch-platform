import java.net.URI
import java.net.URISyntaxException
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.google.services) apply false
}

// google-services.json is intentionally untracked. Apply the plugin only when
// the local Firebase config exists so a clean clone still builds without it.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Release signing credentials live in android/keystore.properties, which is
// untracked (see docs/08-operations-testing-and-release.md). The file is optional
// so debug builds still work on a clean clone; without it, release output stays
// unsigned.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val releaseSigningKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val hasReleaseSigning = keystorePropertiesFile.isFile &&
    releaseSigningKeys.all { !keystoreProperties.getProperty(it).isNullOrBlank() }

if (keystorePropertiesFile.isFile && !hasReleaseSigning) {
    logger.warn(
        "android/keystore.properties is incomplete (need ${releaseSigningKeys.joinToString()}); " +
            "release APK/AAB will be unsigned."
    )
} else if (!keystorePropertiesFile.isFile) {
    logger.warn(
        "android/keystore.properties not found; debug builds are unaffected, " +
            "but release APK/AAB will be unsigned. " +
            "See docs/08-operations-testing-and-release.md."
    )
}

// ===========================================================================
// DISTRIBUTION ENDPOINT CONTRACT — OWNER-APPROVED HARD BUILD FAILURE
// ===========================================================================
// A DISTRIBUTABLE release is only honest when it was built against real,
// HTTPS-only, credential-free production endpoints. Producing one from a
// development, emulator, tunnel or placeholder endpoint — or from no endpoint
// at all — is now a BUILD FAILURE rather than a runtime crash after delivery.
//
// WHERE THE GATE RUNS. `validateDistributionReleaseEndpoints` is wired as a
// dependency of AGP's own per-build-type anchor `preReleaseBuild`. That anchor
// is shared by BOTH production paths, verified from the real AGP 9.4.1 task
// graph rather than assumed (dry-run logs in
// artifacts/android-release-closeout/raw/config-proofs/00-agp-task-graph-*.log):
//
//   APK : :app:preBuild -> :app:preReleaseBuild -> ... compileReleaseKotlin ...
//         -> :app:minifyReleaseWithR8 -> :app:packageRelease -> :app:assembleRelease
//   AAB : :app:preBuild -> :app:preReleaseBuild -> ... -> :app:buildReleasePreBundle
//         -> :app:packageReleaseBundle -> :app:signReleaseBundle -> :app:bundleRelease
//
// (`:app:bundleRelease` does NOT pass through `:app:packageRelease`, so anchoring
// on `packageRelease` or on `assembleRelease` would have left the AAB path
// unguarded. `preReleaseBuild` is the outermost task both paths share.)
//
// WHAT IS *NOT* AFFECTED. The anchor is release-only. `assembleDebug`, `test`,
// `lint`, `projects` and IDE sync never reach it (same folder:
// 00-graph-reach-*.log), so a workstation with no distribution properties keeps
// working normally: only distribution artifact production is blocked.
//
// NO NETWORK I/O. Every rule below is a pure `java.net.URI` parse plus
// syntactic/lexical checks; nothing resolves DNS or opens a socket during
// configuration or execution.
//
// The previous behaviour — log a warning and ship an APK whose Retrofit client
// throws at startup — is deleted on purpose. See
// artifacts/android-release-closeout/release-configuration-contract.md.
// ===========================================================================

/**
 * The release/QA endpoint gate.
 *
 * Implemented as a real task type with annotated properties rather than a `doLast { }`
 * closure: a closure declared in a build script captures the script object, which cannot be
 * stored in the configuration cache, and Gradle 9 fails the build when that happens
 * (observed: "cannot serialize Gradle script object references"). This form is
 * configuration-cache safe and gives correct input tracking, so changing a -P value
 * invalidates a cached configuration instead of reusing a stale verdict.
 */
abstract class ValidateEndpointsTask : DefaultTask() {

    /** Gradle property name reported in messages. */
    @get:Input
    abstract val gatewayPropertyName: Property<String>

    @get:Input
    abstract val identityPropertyName: Property<String>

    /** Raw property values; absent when the property was never supplied. */
    @get:Input
    @get:Optional
    abstract val gatewayValue: Property<String>

    @get:Input
    @get:Optional
    abstract val identityValue: Property<String>

    /** True only for the explicitly NON-DISTRIBUTABLE qaRelease variant. */
    @get:Input
    abstract val allowDevelopmentHosts: Property<Boolean>

    /**
     * Narrow demo transport: accept a cleartext base URL **only** when the host is
     * loopback (127.0.0.1/localhost), which on a device means the USB link mapped by
     * `adb reverse`. Every non-loopback host still has to be HTTPS, and the default is
     * false so a normal qaRelease never weakens the rule by accident.
     */
    @get:Input
    abstract val allowLoopbackCleartext: Property<Boolean>

    @get:Input
    abstract val failureHeadline: Property<String>

    @get:Internal
    abstract val remediationHint: Property<String>

    @TaskAction
    fun validate() {
        val allowDev = allowDevelopmentHosts.getOrElse(false)
        val allowLoopbackCleartextValue = allowLoopbackCleartext.getOrElse(false)
        val problems =
            violations(gatewayPropertyName.get(), gatewayValue.orNull, allowDev, allowLoopbackCleartextValue) +
                violations(identityPropertyName.get(), identityValue.orNull, allowDev, allowLoopbackCleartextValue)
        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine(failureHeadline.get())
                    appendLine(
                        "Rule: an endpoint must be an explicit HTTPS base URL that Retrofit " +
                            "accepts, with no credentials and no development host."
                    )
                    problems.forEach { appendLine("  - $it") }
                    append(remediationHint.get())
                }
            )
        }
        logger.lifecycle(
            "Endpoint contract satisfied: ${gatewayPropertyName.get()} and " +
                "${identityPropertyName.get()} are acceptable base URLs."
        )
    }

    /** Every reason [rawValue] cannot be used as an endpoint. Empty list = accepted. */
    private fun violations(
        property: String,
        rawValue: String?,
        allowDevelopmentHosts: Boolean,
        allowLoopbackCleartext: Boolean = false
    ): List<String> {
        val problems = mutableListOf<String>()
        val shown = rawValue?.let(::redactUserInfo) ?: "<absent>"

        if (rawValue == null) {
            problems += "[missing-property] `$property` was not provided (received value: <absent>). " +
                "Rule: this build requires an explicit -P$property=https://<host>/ value; there " +
                "is no fallback and no default."
            return problems
        }
        if (rawValue.isBlank()) {
            problems += "[blank-value] `$property` is empty or whitespace-only " +
                "(received value: \"$shown\"). Rule: it must be a non-empty absolute HTTPS base URL."
            return problems
        }
        if (rawValue != rawValue.trim()) {
            problems += "[surrounding-whitespace] `$property` has leading or trailing whitespace " +
                "(received value: \"$shown\"). Rule: the value is used verbatim as a Retrofit base URL."
        }

        val candidate = rawValue.trim()
        val uri = try {
            URI(candidate)
        } catch (failure: URISyntaxException) {
            problems += "[malformed-url] `$property` is not a valid URI " +
                "(received value: \"$shown\"; java.net.URI said: ${failure.reason}). Rule: the " +
                "value must parse as an absolute URI."
            return problems
        }

        if (uri.isOpaque) {
            problems += "[opaque-uri] `$property` is an opaque URI with no \"//\" authority " +
                "(received value: \"$shown\"). Rule: a base URL must be hierarchical and absolute."
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            val loopbackHost = uri.host?.removeSurrounding("[", "]")?.lowercase()?.removeSuffix(".")
            val loopbackCleartextAllowed = allowLoopbackCleartext &&
                (loopbackHost == "127.0.0.1" || loopbackHost == "localhost")
            if (!loopbackCleartextAllowed) {
                problems += "[non-https-scheme] `$property` uses scheme \"${uri.scheme}\" " +
                    "(received value: \"$shown\"). Rule: only https is shippable; cleartext http is " +
                    "never acceptable."
            }
        }
        val host = uri.host
        if (host == null) {
            problems += "[missing-host] `$property` has no host component " +
                "(received value: \"$shown\"). Rule: a base URL must carry a host."
        }
        if (uri.rawUserInfo != null) {
            problems += "[embedded-credentials] `$property` embeds user-info credentials " +
                "(received value: \"$shown\"). Rule: credentials must never be part of a base " +
                "URL; supply them at runtime."
        }
        if (uri.rawAuthority.isNullOrEmpty()) {
            problems += "[empty-authority] `$property` has an empty authority " +
                "(received value: \"$shown\"). Rule: a base URL must carry a non-empty authority."
        }
        // java.net.URI accepts any integer port (:0 and :99999 both parse - measured in
        // 01-uri-semantics-probe.txt), so the range is checked explicitly.
        if (uri.port != -1 && uri.port !in 1..65535) {
            problems += "[invalid-port] `$property` declares port ${uri.port} " +
                "(received value: \"$shown\"). Rule: an explicit port must be 1..65535."
        }

        if (host != null && !allowDevelopmentHosts) {
            val normalized = host.removeSurrounding("[", "]").lowercase().removeSuffix(".")
            val parsedV4 = parseIpv4(normalized)
            val mappedV4 = if (parsedV4 == null) mappedIpv4(normalized) else null
            val octets = parsedV4?.first ?: mappedV4
            val canonical = octets?.joinToString(".")
            // Shows the reduced address whenever the spelling differs, so a reader can see why
            // a value that does not literally say "127.0.0.1" was refused.
            val asWritten = if (canonical != null && canonical != normalized) {
                " (\"$normalized\" denotes $canonical)"
            } else {
                ""
            }

            if (parsedV4 != null && parsedV4.second) {
                problems += "[non-canonical-address-literal] `$property` writes an IPv4 address in a " +
                    "non-canonical spelling (received value: \"$shown\"; \"$normalized\" denotes " +
                    "$canonical). Rule: bare-integer, shortened and leading-zero forms are the " +
                    "classic way to slip a loopback or development host past a lexical check, so " +
                    "the host must be written canonically."
            }

            when {
                isLocalName(normalized) ->
                    problems += "[loopback-or-unspecified-host] `$property` points at loopback or " +
                        "an unspecified address \"$normalized\" (received value: \"$shown\"). " +
                        "Rule: localhost, localhost.localdomain, *.localhost, ::1 and 0.0.0.0 are " +
                        "not distributable."
                canonical != null && canonical in DEVELOPMENT_HOSTS ->
                    problems += "[development-host] `$property` points at the development host " +
                        "$canonical$asWritten (received value: \"$shown\"). Rule: emulator aliases, " +
                        "workstation LAN addresses and Docker host aliases are not distributable."
                octets != null && isLoopbackOctets(octets) ->
                    problems += "[loopback-or-unspecified-host] `$property` points at loopback " +
                        "address $canonical$asWritten (received value: \"$shown\"). Rule: the whole " +
                        "127.0.0.0/8 block is not distributable, in any spelling."
                octets != null && isUnspecifiedOctets(octets) ->
                    problems += "[loopback-or-unspecified-host] `$property` points at the " +
                        "unspecified address $canonical$asWritten (received value: \"$shown\"). " +
                        "Rule: 0.0.0.0 — and its bare-integer spelling 0 — is a bind address, " +
                        "never a target."
                // RFC 1918. Scope is deliberately literal-only: this rejects an IPv4 literal
                // written inside a private block, which is what an operator actually types for a
                // workstation or LAN staging host. It does NOT resolve names, so a DNS name that
                // happens to resolve into a private range is out of scope — establishing that
                // would need resolver I/O at configuration time, which this build forbids. No
                // build-time literal check can say anything about runtime network reachability
                // or DNS; it only refuses a value that cannot be a public production endpoint.
                octets != null && isPrivateOctets(octets) ->
                    problems += "[private-network-host] `$property` points at the private " +
                        "network address $canonical$asWritten (received value: \"$shown\"). " +
                        "Rule: RFC 1918 literals (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16) " +
                        "are workstation, LAN and container addresses, not reachable public " +
                        "production endpoints. This checks the literal only; a private-range " +
                        "endpoint must be configured in the non-distributable QA variant, which " +
                        "permits it explicitly."
                normalized in DEVELOPMENT_HOSTS ->
                    problems += "[development-host] `$property` points at the development host " +
                        "\"$normalized\" (received value: \"$shown\"). Rule: emulator aliases, " +
                        "workstation LAN addresses and Docker host aliases are not distributable."
                matchesSuffix(normalized, LOOPBACK_ALIAS_SUFFIXES) ->
                    problems += "[loopback-alias-host] `$property` uses a wildcard DNS name that " +
                        "resolves to loopback, \"$normalized\" (received value: \"$shown\"). Rule: " +
                        "localtest.me, nip.io and sslip.io map arbitrary labels onto 127.0.0.1, so " +
                        "any name under them is a loopback endpoint wearing a hostname."
                matchesSuffix(normalized, QUICK_TUNNEL_SUFFIXES) ->
                    problems += "[quick-tunnel-host] `$property` points at an ephemeral tunnel or " +
                        "port-forward host \"$normalized\" (received value: \"$shown\"). Rule: " +
                        "trycloudflare, ngrok, localtunnel, tunnel.app, serveo and loca.lt names " +
                        "are development-only and never distributable."
                matchesSuffix(normalized, PLACEHOLDER_SUFFIXES) ->
                    problems += "[development-default] `$property` points at the placeholder host " +
                        "\"$normalized\" (received value: \"$shown\"). Rule: an unfilled " +
                        "documentation domain (example, example.com/net/org and their subdomains) " +
                        "is a development default, not a deployment."
            }
        }

        // Retrofit compatibility: Retrofit.Builder().baseUrl(...) requires http/https with a
        // non-empty authority and a path ENDING IN '/', and throws at runtime otherwise.
        if (!candidate.endsWith("/")) {
            problems += "[retrofit-missing-trailing-slash] `$property` does not end with '/' " +
                "(received value: \"$shown\"). Rule: Retrofit rejects a base URL without a " +
                "trailing slash at runtime, so it is rejected at build time instead."
        }
        return problems
    }

    /** 127.0.0.0/8, expressed as canonical octets. */
    private fun isLoopbackOctets(octets: List<Int>): Boolean = octets[0] == 127

    /** 0.0.0.0, expressed as canonical octets. */
    private fun isUnspecifiedOctets(octets: List<Int>): Boolean = octets.all { it == 0 }

    /**
     * Parses an IPv4 address literal WITHOUT any name resolution, using the reading the
     * platform's own address parser applies (measured, see 01b-uri-host-form-probe.txt):
     *
     *  - a bare 32-bit integer ("2130706433", "0") is the whole address;
     *  - 1..4 dotted parts, where the last part covers the remaining bytes;
     *  - leading zeros are DECIMAL, not octal: "010" is 10, exactly as InetAddress reads it
     *    on this platform ("010.0.2.2" -> 10.0.2.2). Treating it as octal would disagree with
     *    the very parser that will open the socket;
     *  - a "0x" prefix is hexadecimal. Belt and braces only: java.net.URI already returns a
     *    null host for such values, so they are rejected earlier as [missing-host].
     *
     * Returns the four octets plus whether the spelling was non-canonical, or null when the
     * text is not an IPv4 literal.
     */
    private fun parseIpv4(host: String): Pair<List<Int>, Boolean>? {
        if (host.isEmpty()) return null
        val parts = host.split('.')
        if (parts.size > 4) return null
        var nonCanonical = parts.size != 4
        val numbers = ArrayList<Long>(parts.size)
        for (part in parts) {
            if (part.isEmpty()) return null
            val lower = part.lowercase()
            val value: Long
            if (lower.startsWith("0x")) {
                val digits = lower.substring(2)
                if (digits.isEmpty() || !digits.all { it in '0'..'9' || it in 'a'..'f' }) return null
                value = digits.toLongOrNull(16) ?: return null
                nonCanonical = true
            } else {
                if (!lower.all { it in '0'..'9' }) return null
                if (lower.length > 1 && lower.startsWith("0")) nonCanonical = true
                value = lower.toLongOrNull() ?: return null
            }
            numbers += value
        }
        val octets = ArrayList<Int>(4)
        for (index in 0 until numbers.size - 1) {
            if (numbers[index] > 255L) return null
            octets += numbers[index].toInt()
        }
        val remaining = 4 - (numbers.size - 1)
        val last = numbers.last()
        if (last > (1L shl (8 * remaining)) - 1) return null
        for (index in 0 until remaining) {
            octets += ((last shr (8 * (remaining - 1 - index))) and 0xFFL).toInt()
        }
        return octets to nonCanonical
    }

    /**
     * Reduces an IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d) IPv6 literal to
     * its four IPv4 octets, so that "the same defect spelled differently" follows the IPv4
     * rules. Pure string arithmetic: nothing is resolved and no InetAddress is constructed.
     */
    private fun mappedIpv4(host: String): List<Int>? {
        if (host.indexOf(':') < 0) return null
        var text = host.removeSurrounding("[", "]").lowercase().substringBefore('%')
        val lastColon = text.lastIndexOf(':')
        if (lastColon >= 0 && text.substring(lastColon + 1).contains('.')) {
            val trailing = parseIpv4(text.substring(lastColon + 1)) ?: return null
            val octets = trailing.first
            val high = (octets[0] shl 8) or octets[1]
            val low = (octets[2] shl 8) or octets[3]
            text = text.substring(0, lastColon + 1) + high.toString(16) + ":" + low.toString(16)
        }
        val groups: List<String> = if (text.contains("::")) {
            val halves = text.split("::", limit = 2)
            val head = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
            val tailGroups = if (halves[1].isEmpty()) emptyList() else halves[1].split(':')
            val fill = 8 - head.size - tailGroups.size
            if (fill < 0) return null
            head + List(fill) { "0" } + tailGroups
        } else {
            text.split(':')
        }
        if (groups.size != 8) return null
        val numbers = groups.map { group ->
            if (group.isEmpty() || group.length > 4) return null
            if (!group.all { it in '0'..'9' || it in 'a'..'f' }) return null
            group.toInt(16)
        }
        val isMapped = numbers.subList(0, 5).all { it == 0 } && numbers[5] == 0xffff
        val isCompatible = numbers.subList(0, 6).all { it == 0 }
        if (!isMapped && !isCompatible) return null
        return listOf(
            (numbers[6] shr 8) and 0xFF,
            numbers[6] and 0xFF,
            (numbers[7] shr 8) and 0xFF,
            numbers[7] and 0xFF
        )
    }

    /** True for a name (or IPv6 literal) that means "this machine" or "no target". */
    private fun isLocalName(normalized: String): Boolean =
        normalized in LOOPBACK_HOSTS ||
            normalized in UNSPECIFIED_HOSTS ||
            normalized.endsWith(".localhost") ||
            normalized == "::1" ||
            normalized == "0:0:0:0:0:0:0:1"

    /** True when [normalized] is one of [suffixes], or a subdomain of one. */
    private fun matchesSuffix(normalized: String, suffixes: List<String>): Boolean =
        suffixes.any { normalized == it || normalized.endsWith(".$it") }

    /**
     * True for RFC 1918 space: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16.
     *
     * Classification is pure octet arithmetic on an already-parsed IPv4 address, so it needs no
     * networking dependency and no resolver. A private-range endpoint is legal only in the
     * non-distributable QA variant, which validates with `allowDevelopmentHosts = true`.
     */
    private fun isPrivateOctets(octets: List<Int>): Boolean {
        if (octets.size != 4) return false
        val (a, b) = octets
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)
    }

    /** Removes user:password@ before a value is printed. Credentials are never echoed. */
    private fun redactUserInfo(raw: String): String {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd < 0) return raw
        val at = raw.indexOf('@', schemeEnd + 3)
        if (at < 0) return raw
        val slash = raw.indexOf('/', schemeEnd + 3)
        if (slash in 0 until at) return raw // '@' belongs to the path, not user-info
        return raw.substring(0, schemeEnd + 3) + "<redacted-user-info>@" + raw.substring(at + 1)
    }

    private companion object {
        /** Hosts this repository uses to develop. */
        val DEVELOPMENT_HOSTS = setOf("10.0.2.2", "192.168.1.225", "host.docker.internal")

        /** Names that always mean "this machine". */
        val LOOPBACK_HOSTS =
            setOf("localhost", "localhost.localdomain", "ip6-localhost", "ip6-loopback")

        /** Valid as a bind address, never as a target. */
        val UNSPECIFIED_HOSTS = setOf("0.0.0.0", "::", "0:0:0:0:0:0:0:0")

        /** Wildcard DNS services that map arbitrary labels onto 127.0.0.1. */
        val LOOPBACK_ALIAS_SUFFIXES = listOf("localtest.me", "nip.io", "sslip.io")

        /** Ephemeral quick tunnels and port-forward services: not distributable. */
        val QUICK_TUNNEL_SUFFIXES = listOf(
            "trycloudflare.com",
            "ngrok.io",
            "ngrok-free.app",
            "ngrok.app",
            "loca.lt",
            "tunnel.app",
            "serveo.net"
        )

        /**
         * Unfilled template/documentation domains. "example" alone covers `example` and any
         * `*.example` host; the three registered names are listed separately because
         * `example.com` is not a subdomain of `example`. Note: `.invalid` is deliberately
         * allowed as the RFC 2606 non-resolvable sentinel used by the compile-only CI build.
         */
        val PLACEHOLDER_SUFFIXES = listOf("example", "example.com", "example.net", "example.org")
    }
}

/** The pinned local-TLS endpoints of the non-distributable `qaRelease` variant (QAGW-1). */
private val QA_GATEWAY_BASE_URL_CONTRACT = "https://10.0.2.2:8443/"
private val QA_IDENTITY_BASE_URL_CONTRACT = "https://10.0.2.2:8444/"

// qaRelease endpoints are always explicit: the pinned local-TLS contract above, or an
// explicit -P override. They never resolve to an empty string.
val qaGatewayBaseUrl =
    providers.gradleProperty("qaGatewayBaseUrl").getOrElse(QA_GATEWAY_BASE_URL_CONTRACT)
val qaIdentityBaseUrl =
    providers.gradleProperty("qaIdentityBaseUrl").getOrElse(QA_IDENTITY_BASE_URL_CONTRACT)

/** Emits a Java/Kotlin string literal for a resolved Gradle property value. */
private fun quoted(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// `qaRelease` is signed with the disposable TEST key only. Values are supplied as Gradle
// properties (never committed, never inside the repository):
//   -PqaStoreFile=<abs path outside the repo> -PqaStorePassword=...
//   -PqaKeyAlias=... -PqaKeyPassword=...
val qaSigningKeys = listOf("qaStoreFile", "qaStorePassword", "qaKeyAlias", "qaKeyPassword")
val qaSigningValues = qaSigningKeys.associateWith { providers.gradleProperty(it).orNull }
val hasQaSigning = qaSigningValues.values.all { !it.isNullOrBlank() }

if (!hasQaSigning) {
    logger.warn(
        "qaRelease signing is not configured (need ${qaSigningKeys.joinToString()}); " +
            "qaRelease output will be unsigned and therefore not installable. " +
            "This affects only the non-distributable QA variant."
    )
}

val validateDistributionReleaseEndpoints =
    tasks.register<ValidateEndpointsTask>("validateDistributionReleaseEndpoints") {
        group = "verification"
        description =
            "Fails unless gatewayBaseUrl/identityBaseUrl are production HTTPS Retrofit base URLs."
        // A gate must always run: never let an up-to-date or cached result stand in for a check.
        outputs.upToDateWhen { false }
        gatewayPropertyName.set("gatewayBaseUrl")
        identityPropertyName.set("identityBaseUrl")
        gatewayValue.set(providers.gradleProperty("gatewayBaseUrl"))
        identityValue.set(providers.gradleProperty("identityBaseUrl"))
        allowDevelopmentHosts.set(false)
        allowLoopbackCleartext.set(false)
        failureHeadline.set("DISTRIBUTION ENDPOINT CONTRACT VIOLATED - release artifact refused.")
        remediationHint.set(
            "Supply them explicitly, for example: " +
                "-PgatewayBaseUrl=https://gateway.<domain>/ " +
                "-PidentityBaseUrl=https://identity.<domain>/ . See " +
                "docs/08-operations-testing-and-release.md and " +
                "artifacts/android-release-closeout/release-configuration-contract.md."
        )
    }

val validateQaReleaseEndpoints =
    tasks.register<ValidateEndpointsTask>("validateQaReleaseEndpoints") {
        group = "verification"
        description =
            "Checks qaRelease endpoints are explicit HTTPS base URLs (development hosts allowed)."
        outputs.upToDateWhen { false }
        gatewayPropertyName.set("qaGatewayBaseUrl")
        identityPropertyName.set("qaIdentityBaseUrl")
        gatewayValue.set(qaGatewayBaseUrl)
        identityValue.set(qaIdentityBaseUrl)
        // qaRelease is deliberately NOT the distributable release: its whole purpose is
        // talking to the local TLS terminator, so dev-host/tunnel rules do not apply.
        allowDevelopmentHosts.set(true)
        // Opt-in USB transport (`adb reverse`): loopback cleartext only.
        allowLoopbackCleartext.set(
            providers.gradleProperty("qaAllowLoopbackCleartext")
                .map { it.equals("true", ignoreCase = true) }
                .orElse(false)
        )
        failureHeadline.set("qaRelease endpoint configuration invalid.")
        remediationHint.set(
            "qaRelease is non-distributable but still needs explicit HTTPS base URLs."
        )
    }

// Variant-aware anchor wiring.
//
// `tasks.matching { it.name == ... }.configureEach { }` binds lazily but FAILS SILENTLY if
// AGP ever renames or drops the anchor: the dependency would simply vanish and the gate
// would never run. `tasks.named(...)`, evaluated once AGP has registered its variant tasks,
// throws UnknownTaskException instead — so a future AGP change breaks the build loudly
// rather than quietly re-opening the hole this contract closes.
//
// Both paths are covered: `preReleaseBuild` precedes :app:packageRelease (APK) and
// :app:buildReleasePreBundle -> :app:packageReleaseBundle (AAB); `preQaReleaseBuild` covers
// only the non-distributable QA variant. Verified against the real graph — see the
// 00-graph-anchor-*.log / 03-graph-anchor-*.log files in the config-proofs folder.
afterEvaluate {
    tasks.named("preReleaseBuild") {
        dependsOn(validateDistributionReleaseEndpoints)
    }
    tasks.named("preQaReleaseBuild") {
        dependsOn(validateQaReleaseEndpoints)
    }
}

android {
    // Pre-release placeholder. May change before external publishing.
    namespace = "dev.ridehailing.mobile"
    // compileSdk 37 is REQUIRED by Compose 1.12.1 artifacts (via BOM 2026.09.00:
    // animation/foundation/material/runtime-saveable/ui all declare
    // compileSdk >= 37 in AAR metadata). targetSdk stays 36: the canonical
    // Mobile baseline remains Android 16 / API 36 runtime behavior.
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.ridehailing.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.3.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // IDENTITY_DEMO_PASSWORD, GATEWAY_BASE_URL and IDENTITY_BASE_URL are
        // declared per build type below: release must never inherit a demo
        // credential or a development-only endpoint from defaultConfig.
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                // storeFile may be absolute or relative to the android/ root.
                // Use forward slashes in keystore.properties (Java properties
                // treats backslashes as escapes).
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
        if (hasQaSigning) {
            create("qaTest") {
                // Disposable TEST key only, stored outside the repository.
                storeFile = rootProject.file(qaSigningValues.getValue("qaStoreFile")!!)
                storePassword = qaSigningValues.getValue("qaStorePassword")
                keyAlias = qaSigningValues.getValue("qaKeyAlias")
                keyPassword = qaSigningValues.getValue("qaKeyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Local development keeps today's behaviour and defaults exactly:
            // emulator host alias plus the development identity demo password.
            // Only debug receives a demo credential or an emulator endpoint.
            buildConfigField(
                "String",
                "IDENTITY_DEMO_PASSWORD",
                "\"${project.findProperty("identityDemoPassword") ?: "ride-demo-local"}\""
            )
            // Physical-device debug builds override these with -PgatewayBaseUrl=...
            // and -PidentityBaseUrl=... (for example http://127.0.0.1:8080/ with
            // `adb reverse`, or the workstation LAN address).
            buildConfigField(
                "String",
                "GATEWAY_BASE_URL",
                "\"${project.findProperty("gatewayBaseUrl") ?: "http://10.0.2.2:8080/"}\""
            )
            buildConfigField(
                "String",
                "IDENTITY_BASE_URL",
                "\"${project.findProperty("identityBaseUrl") ?: "http://10.0.2.2:8081/"}\""
            )
        }
        release {
            // AGP 9.3+ simplified optimization DSL (AGP 9.3.0 release notes:
            // "Introduces an updated optimization DSL ... use the new optimization
            // block"; developer.android.com/topic/performance/app-optimization/
            // enable-app-optimization). It enables R8 code shrinking, optimization,
            // obfuscation and resource optimization in one surface, and supplies the
            // Android default keep rules equivalent to proguard-android-optimize.txt.
            // The legacy isMinifyEnabled/isShrinkResources/proguardFiles surface is
            // deliberately not mixed in. Project keep rules are read automatically
            // from src/main/keepRules/*.keep.
            optimization {
                enable = true
            }
            // Release must never carry a demo credential or a development endpoint.
            // Both endpoints are REQUIRED build properties; the empty fallbacks
            // below are unreachable because validateDistributionReleaseEndpoints
            // fails the build before any release task compiles or packages.
            buildConfigField("String", "IDENTITY_DEMO_PASSWORD", "\"\"")
            buildConfigField(
                "String",
                "GATEWAY_BASE_URL",
                "\"${project.findProperty("gatewayBaseUrl") ?: ""}\""
            )
            buildConfigField(
                "String",
                "IDENTITY_BASE_URL",
                "\"${project.findProperty("identityBaseUrl") ?: ""}\""
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // -------------------------------------------------------------------
        // qaRelease — NON-DISTRIBUTABLE secure local HTTPS verification variant.
        // It exists so authenticated runtime verification can exercise the REAL
        // optimized (R8-shrunk, non-debuggable) code path against a local TLS
        // proxy, which the distributable release cannot do.
        //
        // Exactly what differs from the `release` distribution variant:
        //  1. applicationId dev.ridehailing.mobile.qa  (distinct package identity,
        //     so it can never be mistaken for, or replace, a real install)
        //  2. versionNameSuffix "-qa-local"           (self-labelling artifact)
        //  3. signingConfig "qaTest"                  (disposable TEST key, not
        //     the distribution key; absent distribution credentials are irrelevant)
        //  4. its own src/qaRelease resources: an AndroidManifest that points
        //     networkSecurityConfig at src/qaRelease/res/xml/network_security_config.xml,
        //     which trusts ONLY the disposable test CA in src/qaRelease/res/raw/.
        //  5. BuildConfig endpoints are the pinned local TLS contract values
        //     (https://10.0.2.2:8443 gateway, https://10.0.2.2:8444 identity),
        //     overridable with -PqaGatewayBaseUrl/-PqaIdentityBaseUrl. They are
        //     always explicit and never blank, never inherited from defaultConfig.
        //  6. NOT subject to validateDistributionReleaseEndpoints: a local test
        //     endpoint such as 10.0.2.2 is legitimate here and forbidden there.
        // Everything else — R8 optimization, shrinking, obfuscation, resource
        // optimization, non-debuggable — is inherited from `release` so the code
        // under test is the shipped code, not a stand-in.
        // NEVER promote, upload or publish this variant.
        // -------------------------------------------------------------------
        create("qaRelease") {
            initWith(getByName("release"))
            isDebuggable = false
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-qa-local"
            // :data/:presentation only declare debug/release; map this app-only
            // variant onto their release output.
            matchingFallbacks += listOf("release")
            // `initWith` copies the DSL state, but R8 equivalence is the whole
            // point of this variant, so it is stated explicitly rather than
            // inherited by accident.
            optimization {
                enable = true
            }
            buildConfigField("String", "IDENTITY_DEMO_PASSWORD", "\"\"")
            buildConfigField("String", "GATEWAY_BASE_URL", quoted(qaGatewayBaseUrl))
            buildConfigField("String", "IDENTITY_BASE_URL", quoted(qaIdentityBaseUrl))
            if (hasQaSigning) {
                signingConfig = signingConfigs.getByName("qaTest")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        aidl = false
        buildConfig = true
        shaders = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":presentation"))
    implementation(project(":data"))
    implementation(project(":domain"))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.androidx.datastore.preferences)

    androidTestImplementation(composeBom)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// ---------------------------------------------------------------------------
// Durable R8 retention verification for Retrofit response types.
//
// Retrofit resolves a service method's response converter on first invocation,
// BEFORE any socket exists. A `@Serializable` response type that R8 shrinks
// away therefore makes every call throw `IllegalArgumentException` with no
// request on the wire, while the build succeeds, every JVM test passes (they run
// on unminified classes) and the app keeps reporting a healthy state.
//
// That is not hypothetical: it is why the Driver location upload produced zero
// requests for two slices. `src/main/keepRules/location-upload-response.keep` is
// the fix, and this gate is what keeps the fix from being silently removed.
//
// It reads R8's own outputs, so it asserts the SHRINKAGE DECISION rather than
// restating the keep rule: a future equivalent mechanism keeps passing, while a
// missing one fails the optimized build.
val retrofitResponseTypesRequiringRetention = listOf(
    "dev.ridehailing.mobile.data.remote.dto.LocationUploadResponseDto",
)

fun registerRetrofitRetentionGate(variantCapitalized: String) {
    val gateName = "verifyRetrofitResponseRetention$variantCapitalized"
    val gate = tasks.register(gateName) {
        group = "verification"
        description =
            "Fails when R8 removes a Retrofit response type that no other code references."
        // AGP names this directory after the variant (qaRelease, release), not after the
        // capitalized form used in task names (minifyQaReleaseWithR8). Resolving the
        // capitalized name only works on a case-insensitive filesystem and fails on
        // Linux CI, so derive the directory from the variant name.
        val variantDirectory = variantCapitalized.replaceFirstChar { it.lowercaseChar() }
        val mappingDirectory = layout.buildDirectory.dir("outputs/mapping/$variantDirectory")
        val requiredTypes = retrofitResponseTypesRequiringRetention
        doLast {
            val directory = mappingDirectory.get().asFile
            val mapping = directory.resolve("mapping.txt")
            val usage = directory.resolve("usage.txt")
            if (!mapping.isFile) {
                throw GradleException(
                    "$gateName: ${mapping.path} is missing; R8 ran but produced no mapping. " +
                        "Retention cannot be verified, so the artifact is not accepted."
                )
            }
            val mappingLines = mapping.readLines()
            val removedClasses = if (usage.isFile) {
                usage.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.contains(' ') }
                    .toSet()
            } else {
                emptySet()
            }
            val failures = mutableListOf<String>()
            requiredTypes.forEach { type ->
                val retained = mappingLines.any { it.startsWith("$type -> ") }
                if (!retained) {
                    failures += "$type is absent from mapping.txt (R8 removed it)"
                }
                if (type in removedClasses) {
                    failures += "$type is listed as removed in usage.txt"
                }
            }
            if (failures.isNotEmpty()) {
                throw GradleException(
                    "$gateName FAILED. A Retrofit response type required at runtime was shrunk " +
                        "away, which makes the corresponding call throw before any request is sent.\n" +
                        failures.joinToString("\n") { "  - $it" } +
                        "\nRestore the retention rule in android/app/src/main/keepRules/."
                )
            }
            logger.lifecycle(
                "$gateName: ${requiredTypes.size} Retrofit response type(s) retained by R8."
            )
        }
    }
    // The gate verifies outputs/mapping/<variant>/mapping.txt, which AGP composes in
    // merge<variant>ComposeMapping AFTER minify<variant>WithR8 (R8 only writes the
    // per-task intermediates/mapping/<variant>/minify<variant>WithR8/mapping.txt).
    // Finalizing on minify made the gate read the artifact before the compose step
    // produced it, so it saw a missing or stale mapping.txt. Finalize on the producer;
    // the gate still runs after R8 because the compose task depends on it, and
    // finalizing here avoids a finalizer->finalized dependency cycle.
    tasks.matching { it.name == "merge${variantCapitalized}ComposeMapping" }.configureEach {
        finalizedBy(gate)
    }
}

registerRetrofitRetentionGate("QaRelease")
registerRetrofitRetentionGate("Release")
