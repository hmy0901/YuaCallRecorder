package com.hmy0901.yuacallrecorder

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 基本 instrumentation smoke test。
 *
 * 注意：本測試僅檢查已安裝套件的識別資訊與備份旗標，
 * 不代表通話錄音、遠端音訊擷取、麥克風併發或任何實機功能已通過驗證。
 */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {

    @Test
    fun packageIdentityAndBackupPolicy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val packageManager = targetContext.packageManager
        val packageName = targetContext.packageName

        assertEquals("com.hmy0901.yuacallrecorder", packageName)

        val packageInfo = packageManager.getPackageInfo(packageName, 0)

        assertEquals("0.1.0-alpha.2", packageInfo.versionName)
        assertEquals(10002L, packageInfo.longVersionCode)

        val applicationInfo = requireNotNull(packageInfo.applicationInfo)
        assertFalse(
            "android:allowBackup 必須關閉（FLAG_ALLOW_BACKUP 不可設定）",
            (applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        )
    }
}
