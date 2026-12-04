package app.aaps.pump.omnipod.common.bledriver.comm.session

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.utils.toHex
import app.aaps.pump.omnipod.common.bledriver.comm.Ids
import app.aaps.pump.omnipod.common.bledriver.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageIO
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessagePacket
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageSendErrorConfirming
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageSendErrorSending
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageType
import app.aaps.pump.omnipod.common.bledriver.comm.message.StringLengthPrefixEncoding
import app.aaps.pump.omnipod.common.bledriver.comm.message.StringLengthPrefixEncoding.Companion.parseKeys
import app.aaps.pump.omnipod.common.bledriver.comm.message.StringLengthPrefixEncoding.Companion.parseOmnipod5Keys
import app.aaps.pump.omnipod.common.bledriver.comm.pair.CommandSigner
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.CommandType
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.NakResponse
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.response.Response

sealed class CommandSendResult
object CommandSendSuccess : CommandSendResult()
data class CommandSendErrorSending(val msg: String) : CommandSendResult()

// This error marks the undefined state
data class CommandSendErrorConfirming(val msg: String) : CommandSendResult()

sealed class CommandReceiveResult
data class CommandReceiveSuccess(val result: Response) : CommandReceiveResult()
data class CommandReceiveError(val msg: String, val result: Response? = null) : CommandReceiveResult()
data class CommandAckError(val result: Response, val msg: String) : CommandReceiveResult()

class Session(
    private val aapsLogger: AAPSLogger,
    private val msgIO: MessageIO,
    private val ids: Ids,
    val sessionKeys: SessionKeys,
    val enDecrypt: EnDecrypt,
    private val commandSigner: CommandSigner? = null
) {

    private var lastCommandSequence: Short? = null

    fun sendCommand(cmd: Command): CommandSendResult {
        sessionKeys.msgSequenceNumber++
        lastCommandSequence = cmd.sequenceNumber
        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command: ${cmd.encoded.toHex()} in packet $cmd")

        val msg = getCmdMessage(cmd)
        for (i in 0..MAX_TRIES) {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command(wrapped): ${msg.payload.toHex()}")

            when (val sendResult = msgIO.sendMessage(msg)) {
                is MessageSendSuccess         ->
                    return CommandSendSuccess

                is MessageSendErrorConfirming -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Error confirming command: $sendResult")
                    return CommandSendErrorConfirming(sendResult.msg)
                }

                is MessageSendErrorSending    ->
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Error sending command: $sendResult")
            }
        }

        val errMsg = "Maximum number of tries reached. Could not send command"
        return CommandSendErrorSending(errMsg)
    }

    @Suppress("ReturnCount")
    fun readAndAckResponse(): CommandReceiveResult {
        var responseMsgPacket: MessagePacket? = null
        for (i in 0..MAX_TRIES) {
            val responseMsg = msgIO.receiveMessage()
            if (responseMsg != null) {
                responseMsgPacket = responseMsg
                break
            }
            aapsLogger.debug(LTag.PUMPBTCOMM, "Error receiving response: $responseMsg")
        }

        responseMsgPacket
            ?: return CommandReceiveError("Could not read response")

        val decrypted = enDecrypt.decrypt(responseMsgPacket)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Received response: $decrypted")

        val response = parseResponse(decrypted)

        sessionKeys.msgSequenceNumber++
        val ack = getAck(responseMsgPacket)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending ACK: ${ack.payload.toHex()} in packet $ack")
        val sendResult = msgIO.sendMessage(ack)
        if (sendResult !is MessageSendSuccess) {
            return CommandAckError(response, "Could not ACK the response: $sendResult")
        }
        if (commandSigner != null && (response is NakResponse || response is AlarmStatusResponse)) {
            return CommandReceiveError("Pod rejected the command or reported a fault", response)
        }
        return CommandReceiveSuccess(response)
    }

    @Throws(CouldNotParseResponseException::class, UnsupportedOperationException::class)
    private fun parseResponse(decrypted: MessagePacket): Response {

        val keys = arrayOf(RESPONSE_PREFIX)
        val data = if (commandSigner == null) parseKeys(keys, decrypted.payload)[0]
        else parseOmnipod5Keys(keys, decrypted.payload)[0]
        aapsLogger.info(LTag.PUMPBTCOMM, "Received decrypted response: ${data.toHex()} in packet: $decrypted")

        if (commandSigner != null) validateOmnipod5Response(data, lastCommandSequence)
        val payload = data.copyOfRange(6, data.size - 2)
        return ResponseUtil.parseResponse(payload, omnipod5 = commandSigner != null)
    }

    private fun getAck(response: MessagePacket): MessagePacket {
        val msg = MessagePacket(
            type = MessageType.ENCRYPTED,
            sequenceNumber = sessionKeys.msgSequenceNumber,
            source = ids.myId,
            destination = ids.podId,
            payload = ByteArray(0),
            eqos = 0,
            ack = true,
            ackNumber = response.sequenceNumber.inc()
        )
        return enDecrypt.encrypt((msg))
    }

    private fun getCmdMessage(cmd: Command): MessagePacket {
        val wrapped = StringLengthPrefixEncoding.formatKeys(
            arrayOf(COMMAND_PREFIX, COMMAND_SUFFIX),
            arrayOf(cmd.encoded, ByteArray(0))
        )

        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command: ${wrapped.toHex()}")

        val signer = commandSigner?.takeIf { cmd.commandType in SIGNED_COMMAND_TYPES }
        val msg = MessagePacket(
            type = if (signer != null) MessageType.ENCRYPTED_SIGNED else MessageType.ENCRYPTED,
            sequenceNumber = sessionKeys.msgSequenceNumber,
            source = ids.myId,
            destination = ids.podId,
            payload = wrapped,
            eqos = 1
        )

        val encrypted = enDecrypt.encrypt(msg)
        if (signer == null) return encrypted
        val signature = signer.signRaw(encrypted.asByteArray())
        require(signature.size == 64) { "Invalid Omnipod 5 command signature length" }
        return encrypted.copy(signatureData = signature)
    }

    fun sendAidSetupCommand(payload: ByteArray, expectedResponsePrefix: String): ByteArray {
        check(commandSigner != null) { "AID setup requires an Omnipod 5 session" }
        sessionKeys.msgSequenceNumber++
        val packet = enDecrypt.encrypt(
            MessagePacket(
                type = MessageType.ENCRYPTED,
                source = ids.myId,
                destination = ids.podId,
                payload = payload,
                sequenceNumber = sessionKeys.msgSequenceNumber,
                eqos = 1
            )
        )
        var sent = false
        repeat(MAX_TRIES + 1) {
            if (!sent) {
                when (msgIO.sendMessage(packet)) {
                    is MessageSendSuccess -> sent = true
                    is MessageSendErrorConfirming -> throw MessageIOException("The pod did not confirm the AID setup command")
                    is MessageSendErrorSending -> Unit
                }
            }
        }
        if (!sent) throw MessageIOException("Could not send the AID setup command")

        val response = (0..MAX_TRIES).firstNotNullOfOrNull { msgIO.receiveMessage() }
            ?: throw MessageIOException("Could not read the AID setup response")
        val decrypted = enDecrypt.decrypt(response).payload
        sessionKeys.msgSequenceNumber++
        if (msgIO.sendMessage(getAck(response)) !is MessageSendSuccess) {
            throw MessageIOException("Could not ACK the AID setup response")
        }
        val prefix = expectedResponsePrefix.toByteArray(Charsets.US_ASCII)
        if (!decrypted.take(prefix.size).toByteArray().contentEquals(prefix)) {
            throw MessageIOException("Unexpected Omnipod 5 AID setup response")
        }
        return decrypted.copyOfRange(prefix.size, decrypted.size)
    }

    companion object {

        private const val COMMAND_PREFIX = "S0.0="
        private const val COMMAND_SUFFIX = ",G0.0"
        private const val RESPONSE_PREFIX = "0.0="

        private const val MAX_TRIES = 4

        private val SIGNED_COMMAND_TYPES = setOf(
            CommandType.PROGRAM_BASAL,
            CommandType.PROGRAM_TEMP_BASAL,
            CommandType.PROGRAM_BOLUS,
            CommandType.PROGRAM_INSULIN,
            CommandType.DEACTIVATE,
            CommandType.STOP_DELIVERY
        )
    }
}
