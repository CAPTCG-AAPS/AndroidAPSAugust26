package app.aaps.pump.omnipod.common.bledriver.comm.pair

fun interface CommandSigner {
    /** Returns the raw 64-byte P-256 signature of the authenticated command bytes. */
    fun signRaw(data: ByteArray): ByteArray
}
