// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.utils

import android.util.Log
import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure Java/Kotlin RFC 5280 X.509v3 self-signed certificate & BKS keystore generator.
 * Lets ordinary users enable encrypted FTPS in one tap without running desktop `keytool`
 * and without adding multi-megabyte BouncyCastle dependencies.
 */
object SelfSignedCertGenerator {

    private const val TAG = "SelfSignedCertGen"
    private const val KEY_ALIAS = "swiftp"
    private const val PASS_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

    data class GenerationResult(val success: Boolean, val errorMessage: String? = null)

    @JvmStatic
    fun generateAndInstall(): GenerationResult {
        return try {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val keyPair = kpg.generateKeyPair()

            val cert = buildSelfSignedX509(keyPair)
            val password = generatePassword(16)
            val passChars = password.toCharArray()
            val storeType = KeyStore.getDefaultType() // BKS on Android

            val keyStore = KeyStore.getInstance(storeType)
            keyStore.load(null, passChars)
            keyStore.setKeyEntry(KEY_ALIAS, keyPair.private, passChars, arrayOf(cert))

            val trustStore = KeyStore.getInstance(storeType)
            trustStore.load(null, passChars)
            trustStore.setCertificateEntry(KEY_ALIAS, cert)

            val cacheDir = App.getAppContext().cacheDir
            FileOutputStream(File(cacheDir, "storej.jks")).use { fos ->
                keyStore.store(fos, passChars)
            }
            FileOutputStream(File(cacheDir, "storeb.bks")).use { fos ->
                trustStore.store(fos, passChars)
            }

            FTPSSockets.putCertPass(password)
            FTPSSockets.resetCachedSsl()
            val stars = "*".repeat(password.length)
            FsSettings.preferences().edit()
                .putString("certPassStar", stars)
                .putBoolean("certKeyStore", true)
                .putBoolean("certTrustStore", true)
                .apply()

            if (!FTPSSockets.checkKeyStore()) {
                return GenerationResult(false, "Keystore self-check failed")
            }
            GenerationResult(true)
        } catch (e: Exception) {
            Log.e(TAG, "Self-signed certificate generation failed", e)
            GenerationResult(false, e.message)
        }
    }

    private fun generatePassword(len: Int): String {
        val rnd = SecureRandom()
        return buildString(len) {
            repeat(len) { append(PASS_CHARS[rnd.nextInt(PASS_CHARS.length)]) }
        }
    }

    /**
     * Encodes an RFC 5280 X.509v3 certificate signed with sha256WithRSAEncryption.
     */
    private fun buildSelfSignedX509(keyPair: java.security.KeyPair): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600L * 1000L) // backdate 1 day for clock skew
        val notAfter = Date(now + 10L * 365L * 24L * 3600L * 1000L) // 10 years
        val serial = BigInteger(63, SecureRandom()).abs().add(BigInteger.ONE)

        // OID 1.2.840.113549.1.1.11 = sha256WithRSAEncryption
        val sigAlgId = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            derNull(),
        )

        // Subject / Issuer: CN=SwiFTP Local Server, O=SwiFTP
        val name = derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)), // CN
                    derUtf8String("SwiFTP Local Server"),
                )
            ),
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 10)), // O
                    derUtf8String("SwiFTP"),
                )
            ),
        )

        val validity = derSequence(
            derTime(notBefore),
            derTime(notAfter),
        )

        // X.509v3 extensions: BasicConstraints(CA=TRUE) + KeyUsage(digitalSignature, keyEncipherment)
        val basicConstraints = derSequence(
            derOid(intArrayOf(2, 5, 29, 19)),
            derBoolean(true),
            derOctetString(derSequence(derBoolean(true))),
        )
        val keyUsage = derSequence(
            derOid(intArrayOf(2, 5, 29, 15)),
            derBoolean(true),
            // BitString: bit 0 (digitalSignature) + bit 2 (keyEncipherment) => 0xA0 with 5 unused bits
            derOctetString(derBitString(byteArrayOf(0xA0.toByte()), 5)),
        )
        val extensions = derContextConstructed(3, derSequence(basicConstraints, keyUsage))

        val tbsCert = derSequence(
            derContextConstructed(0, derInteger(BigInteger.valueOf(2))), // version v3 (2)
            derInteger(serial),
            sigAlgId,
            name, // issuer
            validity,
            name, // subject
            keyPair.public.encoded, // already DER-encoded SubjectPublicKeyInfo
            extensions,
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCert)
        val sigBytes = signer.sign()

        val fullCertDer = derSequence(
            tbsCert,
            sigAlgId,
            derBitString(sigBytes, 0),
        )

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
        } else {
            val bytes = mutableListOf<Byte>()
            var rem = len
            while (rem > 0) {
                bytes.add(0, (rem and 0xFF).toByte())
                rem = rem ushr 8
            }
            out.write(0x80 or bytes.size)
            for (b in bytes) out.write(b.toInt() and 0xFF)
        }
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (c in chunks) out.write(c)
        return out.toByteArray()
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))
    private fun derContextConstructed(tagNum: Int, item: ByteArray): ByteArray =
        derTag(0xA0 or tagNum, item)
    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)
    private fun derBoolean(v: Boolean): ByteArray = byteArrayOf(0x01, 0x01, if (v) 0xFF.toByte() else 0x00)
    private fun derInteger(v: BigInteger): ByteArray = derTag(0x02, v.toByteArray())
    private fun derOctetString(bytes: ByteArray): ByteArray = derTag(0x04, bytes)
    private fun derUtf8String(s: String): ByteArray = derTag(0x0C, s.toByteArray(Charsets.UTF_8))

    private fun derBitString(bytes: ByteArray, unusedBits: Int): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = unusedBits.toByte()
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derTag(0x03, content)
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = IntArray(6)
            var count = 0
            stack[count++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[count++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in count - 1 downTo 0) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derTime(date: Date): ByteArray {
        // GeneralizedTime (YYYYMMDDHHMMSSZ) supports dates beyond 2049 cleanly
        val sdf = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return derTag(0x18, sdf.format(date).toByteArray(Charsets.US_ASCII))
    }
}
