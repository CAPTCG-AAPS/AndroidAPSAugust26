package app.aaps.pump.omnipod.common.bledriver.comm.pair

data class PairResult(val ltk: ByteArray, val msgSeq: Byte) {
    init {
        require(ltk.size == 16) { "LTK length must be 16 bytes" }
    }

    override fun toString(): String = "PairResult(msgSeq=$msgSeq)"
}
