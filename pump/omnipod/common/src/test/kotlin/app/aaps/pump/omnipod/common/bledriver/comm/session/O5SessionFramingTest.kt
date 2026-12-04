package app.aaps.pump.omnipod.common.bledriver.comm.session

import app.aaps.pump.omnipod.common.bledriver.comm.Id
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessagePacket
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageType
import app.aaps.pump.omnipod.common.bledriver.pod.util.MessageUtil
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.ByteBuffer

class O5SessionFramingTest {

    @Test
    fun signedPacketSeparatesTheSignatureFromTheEncryptedBody() {
        val ciphertextAndTag = ByteArray(20) { (it + 1).toByte() }
        val signature = ByteArray(64) { (it + 20).toByte() }
        val packet = MessagePacket(
            type = MessageType.ENCRYPTED_SIGNED,
            source = Id.fromLong(1),
            destination = Id.fromLong(2),
            payload = ciphertextAndTag,
            sequenceNumber = 3,
            eqos = 1,
            signatureData = signature
        )

        val encoded = packet.asByteArray()
        val parsed = MessagePacket.parseOmnipod5(encoded)
        assertThat(encoded.size).isEqualTo(16 + ciphertextAndTag.size + signature.size)
        assertThat(parsed.type).isEqualTo(MessageType.ENCRYPTED_SIGNED)
        assertThat(parsed.payload).isEqualTo(ciphertextAndTag)
        assertThat(parsed.signatureData).isEqualTo(signature)
    }

    @Test
    fun responseRequiresValidCrcAndTheNextSequenceWithWraparound() {
        val prefix = ByteBuffer.allocate(7).putInt(1).putShort(0).put(0x1d.toByte()).array()
        val crc = ByteBuffer.allocate(2).putShort(MessageUtil.createCrc(prefix)).array()
        val response = prefix + crc
        validateOmnipod5Response(response, 15)

        assertThrows<CouldNotParseResponseException> { validateOmnipod5Response(response, 14) }
        val corrupted = response.copyOf().apply { this[6] = 0 }
        assertThrows<CouldNotParseResponseException> { validateOmnipod5Response(corrupted, 15) }
    }
}
