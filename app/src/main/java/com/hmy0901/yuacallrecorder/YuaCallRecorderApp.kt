package com.hmy0901.yuacallrecorder

import android.app.Application
import com.hmy0901.yuacallrecorder.audio.RecordingSessionController
import com.hmy0901.yuacallrecorder.storage.ExportManager
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore
import com.hmy0901.yuacallrecorder.storage.RecordingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class YuaCallRecorderApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var recordingRepository: RecordingRepository
        private set
    lateinit var exportManager: ExportManager
        private set
    lateinit var importedRecordingStore: ImportedRecordingStore
        private set

    @Volatile
    var isRecoveryCompleted: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        recordingRepository = RecordingRepository(this)
        exportManager = ExportManager(this, recordingRepository)
        importedRecordingStore = ImportedRecordingStore(this)

        // Recover any orphaned .inprogress-* session directories (never marked COMPLETE)
        // only when no active capture is running, and block capture start until finished
        // so recovery can never race with a brand-new recording session.
        appScope.launch {
            try {
                if (!RecordingSessionController.isRecording()) {
                    runCatching { recordingRepository.recoverOrphanedSessions() }
                }
            } finally {
                isRecoveryCompleted = true
            }
            runCatching { exportManager.cleanupStaleExports() }
            runCatching { importedRecordingStore.cleanupOrphanedStagingDirs() }
        }
    }
}
