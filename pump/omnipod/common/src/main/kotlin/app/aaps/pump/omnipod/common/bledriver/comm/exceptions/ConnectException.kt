package app.aaps.pump.omnipod.common.bledriver.comm.exceptions

open class ConnectException(val msg: String) : Exception(msg)

internal class MissingPodServiceException(message: String) : ConnectException(message)
