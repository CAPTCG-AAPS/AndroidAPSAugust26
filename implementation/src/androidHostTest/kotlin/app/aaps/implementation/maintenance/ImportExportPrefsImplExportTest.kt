package app.aaps.implementation.maintenance

import android.content.ContentResolver
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.maintenance.CloudStorageProvider
import app.aaps.core.interfaces.maintenance.ExportResult
import app.aaps.core.interfaces.maintenance.Prefs
import app.aaps.core.interfaces.maintenance.FileListProvider
import app.aaps.core.interfaces.protection.ExportPasswordDataStore
import app.aaps.core.interfaces.sharedPreferences.KeyValueStore
import app.aaps.core.interfaces.storage.Storage
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.userEntry.UserEntryPresentationHelper
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.StringKey
import app.aaps.core.objects.crypto.CryptoUtil
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.implementation.maintenance.cloud.CloudConstants
import app.aaps.implementation.maintenance.cloud.CloudStorageManager
import app.aaps.implementation.maintenance.formats.EncryptedPrefsFormat
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ImportExportPrefsImplExportTest : TestBaseWithProfile() {

    @Mock lateinit var sp: KeyValueStore
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var exportPasswordDataStore: ExportPasswordDataStore
    @Mock lateinit var encryptedPrefsFormat: EncryptedPrefsFormat
    @Mock lateinit var prefFileList: FileListProvider
    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var dataInbox: DataInbox
    @Mock lateinit var cloudStorageManager: CloudStorageManager
    @Mock lateinit var userEntryPresentationHelper: UserEntryPresentationHelper
    @Mock lateinit var storage: Storage
    @Mock lateinit var cryptoUtil: CryptoUtil
    @Mock lateinit var applier: PreferenceImportApplier

    private lateinit var sut: ImportExportPrefsImpl

    @BeforeEach
    fun setUp() {
        sut = ImportExportPrefsImpl(
            aapsLogger, rh, sp, preferences, config, persistenceLayer, rxBus, exportPasswordDataStore, encryptedPrefsFormat,
            prefFileList, dateUtil, uiInteraction, context, dataInbox, activePlugin, cloudStorageManager,
            userEntryPresentationHelper, storage, cryptoUtil, applier
        )
        whenever(rh.gs(any<Int>())).thenReturn("msg")
        whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(false)
        whenever(preferences.get(BooleanNonKey.ExportSettingsCloudEnabled)).thenReturn(false)
    }

    @Test
    fun cancelingAnExportLeavesNoBackupFile() {
        prepareManualExport()

        assertThat(sut.prepareExport()?.fileName).isEqualTo("first.json")

        verify(prefFileList, never()).newPreferenceFile(any())
    }

    @Test
    fun confirmingAfterCancelingCreatesOnlyTheNewlyConfirmedFile() = runTest {
        prepareManualExport()
        val file = mock<DocumentFile>()
        whenever(prefFileList.newPreferenceFile("second.json")).thenReturn(file)
        whenever(sp.getAll()).thenReturn(emptyMap<String, Any>())
        whenever(config.FLAVOR).thenReturn("full")
        whenever(config.VERSION_NAME).thenReturn("test")
        whenever(config.currentDeviceModelString).thenReturn("test device")
        whenever(preferences.get(StringKey.GeneralInstanceName)).thenReturn("Test instance")

        assertThat(sut.prepareExport()?.fileName).isEqualTo("first.json")
        assertThat(sut.prepareExport()?.fileName).isEqualTo("second.json")
        verify(prefFileList, never()).newPreferenceFile(any())

        assertThat(sut.executeExport(PASSWORD)).isEqualTo(ExportResult(localSuccess = true))

        verify(prefFileList, never()).newPreferenceFile("first.json")
        verify(prefFileList).newPreferenceFile("second.json")
        val exported = argumentCaptor<Prefs>()
        verify(encryptedPrefsFormat).savePreferences(eq(file), exported.capture(), eq(PASSWORD))
        assertThat(exported.firstValue.metadata[PrefsMetadataKeyImpl.DEVICE_NAME]?.value).isEqualTo("Test instance")
    }

    @Test
    fun aFileThatCannotBeCreatedAfterConfirmationIsReportedAsFailure() = runTest {
        prepareManualExport()
        assertThat(sut.prepareExport()?.fileName).isEqualTo("first.json")

        assertThat(sut.executeExport(PASSWORD)).isEqualTo(ExportResult(localSuccess = false))
        verify(prefFileList).newPreferenceFile("first.json")
    }

    private fun prepareManualExport() {
        whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(true)
        whenever(prefFileList.ensurePreferenceDirExists()).thenReturn(mock<DocumentFile>())
        whenever(prefFileList.newPreferenceFileName()).thenReturn("first.json", "second.json")
        whenever(exportPasswordDataStore.getPasswordFromDataStore()).thenReturn(Triple("", false, false))
    }

    /** It used to start the upload in the background and report success before the upload ran. */
    @Test
    fun unattendedCloudExport_waitsForTheUpload_andReportsItsFailure() = runTest {
        val provider = cloudOnly()
        whenever(provider.testConnection()).thenReturn(false)

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = false))
    }

    @Test
    fun unattendedCloudExport_thatDoesNotAnswer_isAFailedUploadAtTheLimit() = runTest {
        val provider = cloudOnly()
        whenever(provider.testConnection()).doSuspendableAnswer { awaitCancellation() }

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = false))
        assertThat(testScheduler.currentTime).isEqualTo(CloudConstants.UNATTENDED_UPLOAD_LIMIT.inWholeMilliseconds)
    }

    /** A selected but unavailable cloud destination counts as a failure. */
    @Test
    fun unattendedExport_withNoPlaceThatCanRun_reportsCloudFailure() = runTest {
        cloudOnly()
        whenever(cloudStorageManager.isCloudStorageActive()).thenReturn(false)

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = false))
    }

    @Test
    fun unattendedExport_waitsForUpload_andReportsBothDestinations(): Unit = runBlocking {
        withTimeout(10_000) {
            val provider = cloudOnly()
            whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(true)
            whenever(prefFileList.newPreferenceFileName()).thenReturn("settings.json")
            whenever(prefFileList.newPreferenceFile("settings.json")).thenReturn(mock<DocumentFile>())
            whenever(sp.getAll()).thenReturn(emptyMap<String, Any>())
            whenever(config.FLAVOR).thenReturn("full")
            whenever(config.VERSION_NAME).thenReturn("test")
            whenever(config.currentDeviceModelString).thenReturn("test device")
            whenever(preferences.get(StringKey.GeneralInstanceName)).thenReturn("Test instance")

            val tempDir = mock<DocumentFile>()
            val tempFile = mock<DocumentFile>()
            val uri = mock<Uri>()
            val resolver = mock<ContentResolver>()
            whenever(prefFileList.ensureTempDirExists()).thenReturn(tempDir)
            whenever(tempDir.createFile(any(), any())).thenReturn(tempFile)
            whenever(tempFile.uri).thenReturn(uri)
            whenever(context.contentResolver).thenReturn(resolver)
            whenever(resolver.openInputStream(uri)).thenReturn(ByteArrayInputStream(byteArrayOf(1)))
            whenever(provider.testConnection()).thenReturn(true)
            val uploadStarted = CompletableDeferred<Unit>()
            val uploadFinished = CompletableDeferred<String?>()
            whenever(provider.uploadFileToPath(any(), any(), any(), any())).doSuspendableAnswer {
                uploadStarted.complete(Unit)
                uploadFinished.await()
            }

            val result = async { sut.exportSharedPreferencesNonInteractive(PASSWORD) }
            uploadStarted.await()
            assertThat(result.isCompleted).isFalse()

            uploadFinished.complete("backup-id")

            assertThat(result.await()).isEqualTo(ExportResult(localSuccess = true, cloudSuccess = true))
            verify(tempFile).delete()
        }
    }

    private fun cloudOnly(): CloudStorageProvider {
        val provider = mock<CloudStorageProvider>()
        whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(false)
        whenever(preferences.get(BooleanNonKey.ExportSettingsCloudEnabled)).thenReturn(true)
        whenever(cloudStorageManager.isCloudStorageActive()).thenReturn(true)
        whenever(cloudStorageManager.getActiveProvider()).thenReturn(provider)
        return provider
    }

    private companion object {

        const val PASSWORD = "password"
    }
}
