// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.updates

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Pure Kotlin implementation of the Haoke signed client-updates v2 verifier (Android platform).
 * Strictly enforces Ed25519 signature over exact decoded payload bytes, schema v2 field whitelists,
 * identity/channel/certificate pinning, expiry/skew bounds, monotonic revision & rollback checks,
 * and OS/ABI compatibility.
 */
object HaokeUpdateVerifier {

    const val DAY_MS = 86_400_000L
    const val AUTOMATIC_INTERVAL_MS = 60_000L
    const val MAX_ENVELOPE_BYTES = 65_536
    const val MAX_PAYLOAD_BYTES = 32_768
    const val CLOCK_SKEW_MS = 300_000L
    const val MAX_VALIDITY_MS = 2L * DAY_MS

    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,79}$")
    private val ANDROID_APP_ID_REGEX = Regex("^[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+$")
    private val HEX64_REGEX = Regex("^[a-f0-9]{64}$")
    private val ISO_UTC_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$")
    private val BASE64_REGEX = Regex("^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$")
    private val PLAIN_FORBIDDEN_REGEX = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F<>]")
    private val ANDROID_ARCHS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

    class UpdateException(val code: String) : Exception(code)

    data class Config(
        val softwareId: String,
        val applicationId: String,
        val channel: String,
        val certificateSha256: String,
        val publicKeys: Map<String, String>,
    )

    data class DeviceInfo(
        val versionCode: Int,
        val sdkInt: Int,
        val supportedAbis: List<String>,
    )

    data class Checkpoint(
        val revision: Int,
        val digest: String,
        val maxVersionCode: Int,
    )

    data class VerifiedRelease(
        val releaseId: String,
        val softwareId: String,
        val versionCode: Int,
        val versionName: String,
        val publishedAt: String,
        val notesZh: String,
        val notesEn: String,
        val pageUrl: String,
        val actionUrl: String,
        val sha256: String,
        val sizeBytes: Long,
        val minSdk: Int,
        val architectures: List<String>,
    )

    data class Receipt(
        val availability: String, // "available", "current", "incompatible", "none", "withdrawn"
        val revision: Int,
        val expiresAtMs: Long,
        val release: VerifiedRelease?,
        val checkpoint: Checkpoint,
    )

    fun feedUrl(config: Config): String {
        val encApp = URLEncoder.encode(config.applicationId, "UTF-8")
        return "https://haoke.org/api/client-updates/v2/Android/$encApp/${config.channel}"
    }

    fun expectedReleaseUrls(config: Config, releaseId: String): Pair<String, String> {
        val sw = URLEncoder.encode(config.softwareId, "UTF-8")
        val ch = URLEncoder.encode(config.channel, "UTF-8")
        val rel = URLEncoder.encode(releaseId, "UTF-8")
        val pageUrl = "https://haoke.org/software/$sw/releases/v2/Android/$ch/$rel"
        val actionUrl = "https://haoke.org/api/client-updates/v2/releases/$sw/Android/$ch/$rel/download"
        return pageUrl to actionUrl
    }

    fun validateConfig(config: Config, device: DeviceInfo) {
        req(ID_REGEX.matches(config.softwareId), "INVALID_CONFIGURATION")
        req(ANDROID_APP_ID_REGEX.matches(config.applicationId) && config.applicationId.length <= 128, "INVALID_CONFIGURATION")
        req(config.channel == "stable" || config.channel == "qa", "INVALID_CONFIGURATION")
        req(HEX64_REGEX.matches(config.certificateSha256), "INVALID_IDENTITY")
        req(config.publicKeys.isNotEmpty(), "MISSING_PIN")
        for (k in config.publicKeys.values) {
            decodeStrictBase64(k, expectedLen = 32, maxLen = 32)
        }
        req(device.versionCode >= 0 && device.sdkInt in 1..999, "INVALID_DEVICE")
        req(device.supportedAbis.any { it in ANDROID_ARCHS }, "INVALID_DEVICE")
    }

    fun verifyEnvelope(
        envelopeText: String,
        config: Config,
        device: DeviceInfo,
        checkpoint: Checkpoint? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Receipt {
        validateConfig(config, device)
        val envBytes = envelopeText.toByteArray(StandardCharsets.UTF_8)
        req(envBytes.size <= MAX_ENVELOPE_BYTES, "INVALID_ENVELOPE")

        val env = try {
            JSONObject(envelopeText)
        } catch (_: Exception) {
            throw UpdateException("INVALID_ENVELOPE")
        }
        requireExactKeys(env, setOf("algorithm", "keyId", "payload", "signature"))

        val algorithm = env.optString("algorithm", "")
        val keyId = env.optString("keyId", "")
        req(algorithm == "Ed25519" && config.publicKeys.containsKey(keyId), "UNTRUSTED_KEY")

        val payloadRaw = decodeStrictBase64(env.optString("payload", ""), null, MAX_PAYLOAD_BYTES)
        val sigBytes = decodeStrictBase64(env.optString("signature", ""), 64, 64)
        val pubKeyBytes = decodeStrictBase64(config.publicKeys.getValue(keyId), 32, 32)

        val verified = Ed25519Verifier.verify(pubKeyBytes, payloadRaw, sigBytes)
        req(verified, "INVALID_SIGNATURE")

        val payloadText = String(payloadRaw, StandardCharsets.UTF_8)
        val payload = try {
            JSONObject(payloadText)
        } catch (_: Exception) {
            throw UpdateException("INVALID_PAYLOAD")
        }
        requireExactKeys(
            payload,
            setOf(
                "schemaVersion", "platform", "softwareId", "applicationId", "channel",
                "identity", "revision", "issuedAt", "expiresAt", "status", "release",
            ),
        )
        req(payload.optInt("schemaVersion", -1) == 2, "UNKNOWN_SCHEMA")
        req(
            payload.optString("platform") == "Android"
                && payload.optString("softwareId") == config.softwareId
                && payload.optString("applicationId") == config.applicationId
                && payload.optString("channel") == config.channel,
            "IDENTITY_MISMATCH",
        )

        val identityObj = payload.optJSONObject("identity") ?: throw UpdateException("INVALID_IDENTITY")
        requireExactKeys(identityObj, setOf("kind", "certificateSha256"))
        req(
            identityObj.optString("kind") == "android"
                && identityObj.optString("certificateSha256") == config.certificateSha256,
            "IDENTITY_MISMATCH",
        )

        val revision = readNonNegInt(payload, "revision", "INVALID_STATE")
        val status = payload.optString("status", "")
        req(status == "none" || status == "published" || status == "withdrawn", "INVALID_STATE")

        val issuedMs = parseStrictUtcIso(payload.optString("issuedAt", ""))
        val expiresMs = parseStrictUtcIso(payload.optString("expiresAt", ""))
        req(
            issuedMs <= nowMs + CLOCK_SKEW_MS
                && expiresMs > nowMs
                && expiresMs > issuedMs
                && (expiresMs - issuedMs) <= MAX_VALIDITY_MS,
            "EXPIRED_OR_FUTURE",
        )

        val availability: String
        val verifiedRelease: VerifiedRelease?

        if (status != "published") {
            req(payload.isNull("release"), "INVALID_STATE")
            req(if (status == "none") revision == 0 else revision > 0, "INVALID_STATE")
            availability = status
            verifiedRelease = null
        } else {
            req(revision > 0, "INVALID_STATE")
            val rel = payload.optJSONObject("release") ?: throw UpdateException("INVALID_RELEASE")
            requireExactKeys(
                rel,
                setOf("releaseId", "softwareId", "versionCode", "versionName", "publishedAt", "notes", "pageUrl", "artifact"),
            )
            val releaseId = rel.optString("releaseId", "")
            val relSw = rel.optString("softwareId", "")
            val relVersionCode = readNonNegInt(rel, "versionCode", "INVALID_RELEASE")
            val relVersionName = rel.optString("versionName", "")
            req(
                ID_REGEX.matches(releaseId)
                    && relSw == config.softwareId
                    && relVersionCode >= 1
                    && isPlainText(relVersionName, 80)
                    && relVersionName.trim().isNotEmpty(),
                "INVALID_RELEASE",
            )
            val publishedMs = parseStrictUtcIso(rel.optString("publishedAt", ""))
            req(publishedMs <= issuedMs + CLOCK_SKEW_MS, "INVALID_TIME")

            val notes = rel.optJSONObject("notes") ?: throw UpdateException("INVALID_NOTES")
            requireExactKeys(notes, setOf("zh", "en"))
            val notesZh = notes.optString("zh", "")
            val notesEn = notes.optString("en", "")
            req(isPlainText(notesZh, 4000) && isPlainText(notesEn, 4000), "INVALID_NOTES")

            val artifact = rel.optJSONObject("artifact") ?: throw UpdateException("INVALID_ARTIFACT")
            requireExactKeys(
                artifact,
                setOf("distribution", "sha256", "sizeBytes", "minOS", "architectures", "actionUrl"),
            )
            val (expPageUrl, expActionUrl) = expectedReleaseUrls(config, releaseId)
            req(
                rel.optString("pageUrl") == expPageUrl && artifact.optString("actionUrl") == expActionUrl,
                "UNTRUSTED_URL",
            )
            req(artifact.optString("distribution") == "direct", "DISTRIBUTION_MISMATCH")
            val sha256 = artifact.optString("sha256", "")
            val sizeBytes = artifact.optLong("sizeBytes", -1L)
            req(HEX64_REGEX.matches(sha256) && sizeBytes >= 1L, "INVALID_ARTIFACT")

            val minOsStr = artifact.optString("minOS", "")
            req(Regex("^\\d{1,3}$").matches(minOsStr), "INVALID_OS_VERSION")
            val minSdk = minOsStr.toInt()

            val archArr = artifact.optJSONArray("architectures") ?: throw UpdateException("INVALID_ARCHITECTURE")
            req(archArr.length() > 0, "INVALID_ARCHITECTURE")
            val archs = mutableListOf<String>()
            val archSet = HashSet<String>()
            for (i in 0 until archArr.length()) {
                val a = archArr.optString(i, "")
                req(a in ANDROID_ARCHS && archSet.add(a), "INVALID_ARCHITECTURE")
                archs.add(a)
            }

            verifiedRelease = VerifiedRelease(
                releaseId = releaseId,
                softwareId = relSw,
                versionCode = relVersionCode,
                versionName = relVersionName,
                publishedAt = rel.optString("publishedAt"),
                notesZh = notesZh,
                notesEn = notesEn,
                pageUrl = expPageUrl,
                actionUrl = expActionUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes,
                minSdk = minSdk,
                architectures = archs,
            )

            availability = when {
                relVersionCode <= device.versionCode -> "current"
                device.sdkInt < minSdk || device.supportedAbis.none { it in archSet } -> "incompatible"
                else -> "available"
            }
        }

        // Canonical business digest excludes ONLY issuedAt and expiresAt
        val business = JSONObject(payload.toString())
        business.remove("issuedAt")
        business.remove("expiresAt")
        val digest = sha256Hex(canonicalJson(business).toByteArray(StandardCharsets.UTF_8))
        val nextCheckpoint = acceptCheckpoint(revision, digest, verifiedRelease?.versionCode ?: 0, checkpoint)

        return Receipt(
            availability = availability,
            revision = revision,
            expiresAtMs = expiresMs,
            release = verifiedRelease,
            checkpoint = nextCheckpoint,
        )
    }

    fun acceptCheckpoint(
        revision: Int,
        digest: String,
        releaseVersionCode: Int,
        prev: Checkpoint?,
    ): Checkpoint {
        if (prev != null) {
            req(prev.revision >= 0 && HEX64_REGEX.matches(prev.digest) && prev.maxVersionCode >= 0, "INVALID_CHECKPOINT")
            req(revision >= prev.revision, "REVISION_ROLLBACK")
            req(revision != prev.revision || digest == prev.digest, "REVISION_CONTENT_CHANGED")
            if (releaseVersionCode > 0) {
                req(releaseVersionCode >= prev.maxVersionCode, "VERSION_ROLLBACK")
            }
        }
        return Checkpoint(
            revision = revision,
            digest = digest,
            maxVersionCode = maxOf(prev?.maxVersionCode ?: 0, releaseVersionCode),
        )
    }

    fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = value.keys().asSequence().toList().sorted()
            keys.joinToString(prefix = "{", postfix = "}", separator = ",") { k ->
                JSONObject.quote(k) + ":" + canonicalJson(value.get(k))
            }
        }
        is JSONArray -> {
            (0 until value.length()).joinToString(prefix = "[", postfix = "]", separator = ",") { i ->
                canonicalJson(value.get(i))
            }
        }
        is String -> JSONObject.quote(value)
        is Boolean, is Number -> value.toString()
        else -> JSONObject.quote(value.toString())
    }

    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_REV = IntArray(128) { -1 }.apply {
        for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
    }

    private fun decodeStrictBase64(value: String, expectedLen: Int?, maxLen: Int): ByteArray {
        val maxChars = ((maxLen + 2) / 3) * 4
        req(value.length <= maxChars && BASE64_REGEX.matches(value), "INVALID_BASE64")
        if (value.isEmpty()) {
            req(expectedLen == null || expectedLen == 0, "INVALID_BASE64")
            return ByteArray(0)
        }
        val pad = when {
            value.endsWith("==") -> 2
            value.endsWith("=") -> 1
            else -> 0
        }
        val outLen = (value.length / 4) * 3 - pad
        req(outLen in 0..maxLen && (expectedLen == null || outLen == expectedLen), "INVALID_BASE64")
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < value.length) {
            val c0 = B64_REV[value[i].code]
            val c1 = B64_REV[value[i + 1].code]
            val c2 = if (value[i + 2] == '=') 0 else B64_REV[value[i + 2].code]
            val c3 = if (value[i + 3] == '=') 0 else B64_REV[value[i + 3].code]
            req(c0 >= 0 && c1 >= 0 && c2 >= 0 && c3 >= 0, "INVALID_BASE64")
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = (triple and 0xFF).toByte()
            i += 4
        }
        req(encodeBase64(out) == value, "INVALID_BASE64")
        return out
    }

    private fun encodeBase64(bytes: ByteArray): String {
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_ALPHABET[(triple ushr 18) and 0x3F])
            sb.append(B64_ALPHABET[(triple ushr 12) and 0x3F])
            sb.append(if (has1) B64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            sb.append(if (has2) B64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun parseStrictUtcIso(value: String): Long {
        req(ISO_UTC_REGEX.matches(value), "INVALID_TIME")
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        val parsed = try {
            sdf.parse(value)?.time
        } catch (_: Exception) {
            null
        } ?: throw UpdateException("INVALID_TIME")
        req(sdf.format(java.util.Date(parsed)) == value, "INVALID_TIME")
        return parsed
    }

    private fun requireExactKeys(obj: JSONObject, expected: Set<String>) {
        val actual = obj.keys().asSequence().toSet()
        req(actual == expected, "INVALID_FIELDS")
    }

    private fun readNonNegInt(obj: JSONObject, key: String, errCode: String): Int {
        val raw = obj.opt(key)
        req(raw is Int || raw is Long, errCode)
        val v = (raw as Number).toLong()
        req(v in 0L..Int.MAX_VALUE.toLong(), errCode)
        return v.toInt()
    }

    private fun isPlainText(s: String, maxLen: Int): Boolean =
        s.length <= maxLen && !PLAIN_FORBIDDEN_REGEX.containsMatchIn(s)

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun req(condition: Boolean, code: String) {
        if (!condition) throw UpdateException(code)
    }
}
