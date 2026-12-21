package app.aaps.pump.omnipod.common.bledriver.comm.legacy.session

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import app.aaps.pump.omnipod.common.bledriver.comm.Ids
import app.aaps.pump.omnipod.common.bledriver.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.io.CharacteristicType
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.io.CmdBleIO
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.io.DataBleIO
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageIO
import app.aaps.pump.omnipod.common.bledriver.comm.session.ConnectionWaitCondition
import app.aaps.pump.omnipod.common.bledriver.comm.session.Session
import app.aaps.pump.omnipod.common.bledriver.comm.session.SessionKeys
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SharedBleConnectionTest {

    @ParameterizedTest
    @EnumSource(value = CharacteristicType::class, names = ["DATA", "O5_DATA"])
    fun `a connection with missing pod services is retried once`(dataType: CharacteristicType) {
        val first = gatt()
        val second = gatt(dataType)
        val connection = TestConnection(dataType, first, second)

        connection.connect(ConnectionWaitCondition(timeoutMs = 1))

        assertThat(connection.attempts).isEqualTo(2)
        assertThat(connection.msgIO).isNotNull()
        verify(first).close()
        verify(second, never()).close()
    }

    @Test
    fun `two links without the required characteristic are closed and fail`() {
        val first = gatt(CharacteristicType.DATA)
        val second = gatt(CharacteristicType.DATA)
        val connection = TestConnection(CharacteristicType.O5_DATA, first, second)

        assertThrows<ConnectException> { connection.connect(ConnectionWaitCondition(timeoutMs = 1)) }

        assertThat(connection.attempts).isEqualTo(2)
        assertThat(connection.msgIO).isNull()
        verify(first).close()
        verify(second).close()
    }

    private fun gatt(dataType: CharacteristicType? = null): BluetoothGatt {
        val gatt = mock<BluetoothGatt>()
        whenever(gatt.services).thenReturn(emptyList())
        if (dataType != null) {
            val service = mock<BluetoothGattService>()
            whenever(service.getCharacteristic(CharacteristicType.CMD.uuid)).thenReturn(mock())
            whenever(service.getCharacteristic(dataType.uuid)).thenReturn(mock())
            whenever(gatt.getService(any())).thenReturn(service)
        }
        return gatt
    }

    private class TestConnection(
        override val dataCharacteristicType: CharacteristicType,
        vararg gatts: BluetoothGatt
    ) : SharedBleConnection(mock<BluetoothDevice>(), mock(), mock(), connectedContext()) {
        private val links = gatts.iterator()
        var attempts = 0
            private set
        override val connectionName = "test pod"

        override fun recordConnectionAttempt() { attempts++ }
        override fun updateConnectionState(state: LifecycleState) = Unit
        override fun connectGatt(): BluetoothGatt = links.next().also {
            bleCommCallbacks.onConnectionStateChange(it, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        }

        override fun discoverServices(gatt: BluetoothGatt, connectionWaitCond: ConnectionWaitCondition): Map<CharacteristicType, BluetoothGattCharacteristic> {
            whenever(gatt.discoverServices()).thenAnswer {
                bleCommCallbacks.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
                true
            }
            return super.discoverServices(gatt, connectionWaitCond)
        }

        override fun createMessageIO(gatt: BluetoothGatt, discovered: Map<CharacteristicType, BluetoothGattCharacteristic>): Pair<CmdBleIO, DataBleIO> =
            mock<CmdBleIO>() to mock<DataBleIO>()

        override fun hello(cmdBleIO: CmdBleIO) = Unit
        override fun createSession(messageIO: MessageIO, ids: Ids, keys: SessionKeys, enDecrypt: EnDecrypt): Session = error("Session is not part of discovery")

        companion object {
            private fun connectedContext(): Context {
                val manager = mock<BluetoothManager>()
                whenever(manager.getConnectionState(any(), any())).thenReturn(BluetoothProfile.STATE_CONNECTED)
                return mock<Context>().also { whenever(it.getSystemService(Context.BLUETOOTH_SERVICE)).thenReturn(manager) }
            }
        }
    }
}
