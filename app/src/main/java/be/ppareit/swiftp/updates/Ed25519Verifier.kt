// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.updates

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Self-contained RFC 8032 Ed25519 signature verifier.
 * Works deterministically on Android API 23..36 and JVM unit tests with zero external providers.
 */
object Ed25519Verifier {

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val I_CONST: BigInteger = BigInteger.valueOf(2)
        .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val P_PLUS_3_DIV_8: BigInteger = P.add(BigInteger.valueOf(3)).shiftRight(3)

    private val BY: BigInteger = BigInteger.valueOf(4)
        .multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
    private val BX: BigInteger = recoverX(BY, false)!!

    private data class ExtPoint(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger,
    )

    private val IDENTITY = ExtPoint(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE_POINT = ExtPoint(BX, BY, BigInteger.ONE, BX.multiply(BY).mod(P))

    @JvmStatic
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val aPoint = decodePoint(publicKey) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val sBytes = signature.copyOfRange(32, 64)
        val rPoint = decodePoint(rBytes) ?: return false

        val s = decodeLittleEndian(sBytes)
        if (s.signum() < 0 || s >= L) return false // reject malleable non-canonical S

        val md = MessageDigest.getInstance("SHA-512")
        md.update(rBytes)
        md.update(publicKey)
        md.update(message)
        val k = decodeLittleEndian(md.digest()).mod(L)

        val lhs = scalarMult(BASE_POINT, s)
        val rhs = pointAdd(rPoint, scalarMult(aPoint, k))
        return pointEquals(lhs, rhs)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val be = ByteArray(bytes.size)
        for (i in bytes.indices) be[bytes.size - 1 - i] = bytes[i]
        return BigInteger(1, be)
    }

    private fun decodePoint(enc: ByteArray): ExtPoint? {
        if (enc.size != 32) return null
        val copy = enc.copyOf()
        val xOdd = (copy[31].toInt() and 0x80) != 0
        copy[31] = (copy[31].toInt() and 0x7F).toByte()
        val y = decodeLittleEndian(copy)
        if (y >= P) return null
        val x = recoverX(y, xOdd) ?: return null
        return ExtPoint(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun recoverX(y: BigInteger, xOdd: Boolean): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val num = y2.subtract(BigInteger.ONE).mod(P)
        val den = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val x2 = num.multiply(den.modInverse(P)).mod(P)
        if (x2.signum() == 0) {
            return if (xOdd) null else BigInteger.ZERO
        }
        var x = x2.modPow(P_PLUS_3_DIV_8, P)
        if (x.multiply(x).mod(P) != x2) {
            x = x.multiply(I_CONST).mod(P)
        }
        if (x.multiply(x).mod(P) != x2) return null
        if (x.testBit(0) != xOdd) {
            x = P.subtract(x)
        }
        return x
    }

    private fun pointAdd(p1: ExtPoint, p2: ExtPoint): ExtPoint {
        val a = p1.y.subtract(p1.x).multiply(p2.y.subtract(p2.x)).mod(P)
        val b = p1.y.add(p1.x).multiply(p2.y.add(p2.x)).mod(P)
        val c = BigInteger.valueOf(2).multiply(D).multiply(p1.t).multiply(p2.t).mod(P)
        val d = BigInteger.valueOf(2).multiply(p1.z).multiply(p2.z).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        val x3 = e.multiply(f).mod(P)
        val y3 = g.multiply(h).mod(P)
        val t3 = e.multiply(h).mod(P)
        val z3 = f.multiply(g).mod(P)
        return ExtPoint(x3, y3, z3, t3)
    }

    private fun scalarMult(point: ExtPoint, scalar: BigInteger): ExtPoint {
        var result = IDENTITY
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) result = pointAdd(result, addend)
            addend = pointAdd(addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun pointEquals(p1: ExtPoint, p2: ExtPoint): Boolean {
        val xEq = p1.x.multiply(p2.z).subtract(p2.x.multiply(p1.z)).mod(P).signum() == 0
        val yEq = p1.y.multiply(p2.z).subtract(p2.y.multiply(p1.z)).mod(P).signum() == 0
        return xEq && yEq
    }
}
