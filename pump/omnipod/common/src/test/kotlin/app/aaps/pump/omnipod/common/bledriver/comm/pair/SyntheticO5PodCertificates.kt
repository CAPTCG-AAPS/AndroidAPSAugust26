package app.aaps.pump.omnipod.common.bledriver.comm.pair

import org.spongycastle.asn1.ASN1Encodable
import org.spongycastle.asn1.ASN1Integer
import org.spongycastle.asn1.ASN1ObjectIdentifier
import org.spongycastle.asn1.DERBitString
import org.spongycastle.asn1.DERSequence
import org.spongycastle.asn1.x500.X500Name
import org.spongycastle.asn1.x509.AlgorithmIdentifier
import org.spongycastle.asn1.x509.BasicConstraints
import org.spongycastle.asn1.x509.Extension
import org.spongycastle.asn1.x509.ExtensionsGenerator
import org.spongycastle.asn1.x509.KeyUsage
import org.spongycastle.asn1.x509.SubjectPublicKeyInfo
import org.spongycastle.asn1.x509.Time
import org.spongycastle.asn1.x509.V3TBSCertificateGenerator
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

internal class SyntheticO5PodCertificates {

    private val keyGenerator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
    private val rootKey = keyGenerator.generateKeyPair()
    private val issuerKey = keyGenerator.generateKeyPair()
    private val leafKey = keyGenerator.generateKeyPair()
    private val rootName = X500Name("CN=Synthetic O5 Root")
    private val issuerName = X500Name("CN=Synthetic O5 Issuer")
    private val leafName = X500Name("CN=Synthetic O5 Pod")
    private val algorithm = AlgorithmIdentifier(ASN1ObjectIdentifier("1.2.840.10045.4.3.2"))

    val root = certificate(1, rootName, rootName, rootKey, rootKey.private, ca = true)
    val intermediate = certificate(2, issuerName, rootName, issuerKey, rootKey.private, ca = true)
    val leaf = certificate(3, leafName, issuerName, leafKey, issuerKey.private, ca = false)

    fun sign(transcript: ByteArray): ByteArray =
        O5CertificateStore.derSignatureToRaw(signWith(leafKey.private, transcript))

    private fun signWith(key: PrivateKey, data: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(data)
        sign()
    }

    private fun certificate(
        serial: Long,
        subjectName: X500Name,
        issuerName: X500Name,
        subjectKey: KeyPair,
        signingKey: PrivateKey,
        ca: Boolean
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val extensions = ExtensionsGenerator().apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(ca))
            addExtension(Extension.keyUsage, true, KeyUsage(if (ca) KeyUsage.keyCertSign else KeyUsage.digitalSignature))
        }
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(serial))
            setSubject(subjectName)
            setIssuer(issuerName)
            setSignature(algorithm)
            setStartDate(Time(Date(now - 60_000L)))
            setEndDate(Time(Date(now + 3_600_000L)))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(subjectKey.public.encoded))
            setExtensions(extensions.generate())
        }.generateTBSCertificate()
        val bytes = DERSequence(arrayOf<ASN1Encodable>(tbs, algorithm, DERBitString(signWith(signingKey, tbs.encoded)))).encoded
        return CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
    }
}
