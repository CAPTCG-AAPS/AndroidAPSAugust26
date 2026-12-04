package app.aaps.pump.omnipod.common.bledriver.comm.session

import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.common.bledriver.pod.util.MessageUtil
import java.nio.ByteBuffer

/** Validate the Omnipod 5 envelope before its response can update delivery state. */
internal fun validateOmnipod5Response(data: ByteArray, sentSequence: Short?) {
    if (data.size < 9) throw CouldNotParseResponseException("Truncated Omnipod 5 response")
    val crcOffset = data.size - 2
    val receivedCrc = ByteBuffer.wrap(data, crcOffset, 2).short
    if (receivedCrc != MessageUtil.createCrc(data.copyOf(crcOffset))) {
        throw CouldNotParseResponseException("Omnipod 5 response CRC mismatch")
    }

    if (sentSequence != null) {
        val receivedSequence = (ByteBuffer.wrap(data, 4, 2).short.toInt() shr 10) and 0x0f
        val expectedSequence = (sentSequence.toInt() + 1) and 0x0f
        if (receivedSequence != expectedSequence) {
            throw CouldNotParseResponseException("Omnipod 5 response sequence mismatch")
        }
    }
}
