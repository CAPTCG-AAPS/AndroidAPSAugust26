package app.aaps.pump.omnipod.common.bledriver.comm.pair

import app.aaps.pump.omnipod.common.bledriver.pod.util.P256Codec
import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey

fun interface O5PodTrust {
    /** Returns the authenticated P-256 public key, or null if the chain is untrusted. */
    fun signingKey(intermediate: ByteArray, leaf: ByteArray): ByteArray?
}

/** Validates the pod's offline certificate chain against explicitly supplied public roots. */
class O5CertificateChainTrust(private val roots: Set<X509Certificate>) : O5PodTrust {

    init {
        require(roots.isNotEmpty()) { "Omnipod 5 pod trust requires at least one root" }
    }

    override fun signingKey(intermediate: ByteArray, leaf: ByteArray): ByteArray? = try {
        val factory = CertificateFactory.getInstance("X.509")
        val issuer = factory.generateCertificate(intermediate.inputStream()) as X509Certificate
        val certificate = factory.generateCertificate(leaf.inputStream()) as X509Certificate
        val key = certificate.publicKey as? ECPublicKey
        val expected = P256Codec.ecParameterSpec()
        if (certificate.basicConstraints >= 0 || certificate.keyUsage?.getOrNull(0) == false ||
            key == null || key.params.curve != expected.curve || key.params.order != expected.order ||
            key.params.generator != expected.generator || key.params.cofactor != expected.cofactor
        ) {
            null
        } else {
            val path = factory.generateCertPath(listOf(certificate, issuer))
            val parameters = PKIXParameters(roots.mapTo(mutableSetOf()) { TrustAnchor(it, null) }).apply {
                isRevocationEnabled = false
            }
            CertPathValidator.getInstance("PKIX").validate(path, parameters)
            P256Codec.encodePublicKey(key)
        }
    } catch (_: GeneralSecurityException) {
        null
    }
}
