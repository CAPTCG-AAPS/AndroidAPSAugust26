package app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan

import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.os.ParcelUuid
import app.aaps.pump.omnipod.common.bledriver.pod.response.VersionResponse
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class BleDiscoveredDeviceTest {

    @Test
    fun `Dash advertisement and version response report the same lot and sequence`() {
        // Upstream captured both fixtures from the same unpaired Dash pod (firmware 4.10.0).
        val serviceIds = listOf("4024", "2470", "000a", "ffff", "fffe", "085a", "0442", "0022", "0975")
        val scanRecord = mock<ScanRecord>()
        val serviceUuids = serviceIds.map { id ->
            mock<ParcelUuid>().also { whenever(it.toString()).thenReturn("0000$id-0000-1000-8000-00805f9b34fb") }
        }
        whenever(scanRecord.serviceUuids).thenReturn(serviceUuids)
        val version = VersionResponse("0115040a000104000402085a04420022097500ffffffff".hexToByteArray())

        val diagnostic = BleDiscoveredDevice(mock<ScanResult>(), scanRecord, 0xffff_fffeL).toString()

        assertThat(diagnostic).contains("lotNo=${version.lotNumber}}")
        assertThat(diagnostic).contains("sequenceNo=${version.podSequenceNumber},")
    }
}
