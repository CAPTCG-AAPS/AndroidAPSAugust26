package app.aaps.pump.omnipod.common.bledriver.pod.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class P256KeyGeneratorTest {

    @Test
    fun `generated peers agree on the shared secret`() {
        val generator = P256KeyGenerator()
        val firstPrivate = generator.generatePrivateKey()
        val secondPrivate = generator.generatePrivateKey()
        val firstPublic = generator.publicFromPrivate(firstPrivate)
        val secondPublic = generator.publicFromPrivate(secondPrivate)

        assertThat(P256Codec.encodePublicKey(P256Codec.decodePublicKey(firstPublic))).isEqualTo(firstPublic)
        assertThat(generator.computeSharedSecret(firstPrivate, secondPublic))
            .isEqualTo(generator.computeSharedSecret(secondPrivate, firstPublic))
    }
}
