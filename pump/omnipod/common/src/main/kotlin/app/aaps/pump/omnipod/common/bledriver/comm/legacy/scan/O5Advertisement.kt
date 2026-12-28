package app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan

import java.util.UUID

/** Parses the Omnipod 5 service UUID used by the Premnirmal o5 discovery path. */
internal object O5Advertisement {

    private const val PREFIX = "ce1f923d-c539-48ea-7300-0a"
    private const val SUFFIX = "00"
    private const val UNPAIRED_CONTROLLER = "fffffffe"

    val unpairedServiceUuid: UUID = UUID.fromString("$PREFIX$UNPAIRED_CONTROLLER$SUFFIX")

    fun serviceUuid(controllerId: Long): UUID =
        UUID.fromString("$PREFIX${controllerId.toString(16).padStart(8, '0')}$SUFFIX")

    fun matchesController(serviceUuids: List<UUID>, controllerId: Long): Boolean =
        serviceUuids.singleOrNull()?.let(::controllerId) == controllerId

    fun controllerId(serviceUuid: UUID): Long? {
        val value = serviceUuid.toString()
        if (!value.startsWith(PREFIX) || !value.endsWith(SUFFIX)) return null
        return value.substring(PREFIX.length, value.length - SUFFIX.length).toLongOrNull(16)
    }

    fun isPairable(serviceUuids: List<UUID>): Boolean = serviceUuids.singleOrNull() == unpairedServiceUuid
}
