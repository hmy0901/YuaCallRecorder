package com.hmy0901.yuacallrecorder

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OTA 更新與安裝流程的基本 instrumentation smoke test。
 *
 * 注意：
 * - 本測試僅檢查已安裝 APK 的 manifest／provider 宣告，不執行下載、驗簽、啟動系統安裝器
 *   或任何實際升級流程，也不代表 OTA 功能已在實機驗證通過。
 * - 本分支（feat/release-scripts-docs）的 alpha.1 manifest 尚未宣告 `INTERNET` 與
 *   `REQUEST_INSTALL_PACKAGES`；待 OTA manifest 變更合併後，本測試才會在實機／模擬器通過。
 *   目前僅完成原始碼撰寫，**尚未在實機執行**。
 */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerSmokeTest {

    @Test
    fun cleartextTrafficIsDisabled() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = targetContext.packageManager
        val packageInfo = packageManager.getPackageInfo(targetContext.packageName, 0)
        val applicationInfo = requireNotNull(packageInfo.applicationInfo)

        assertFalse(
            "android:usesCleartextTraffic 必須關閉（FLAG_USES_CLEARTEXT_TRAFFIC 不可設定），" +
                "更新檢查與下載只能使用 HTTPS",
            (applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0
        )
    }

    @Test
    fun updatePermissionsAreDeclared() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = targetContext.packageManager
        val packageInfo = packageManager.getPackageInfo(
            targetContext.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requestedPermissions = packageInfo.requestedPermissions?.toSet().orEmpty()

        assertTrue(
            "manifest 必須宣告 INTERNET 以提供 HTTPS 更新檢查與下載",
            Manifest.permission.INTERNET in requestedPermissions
        )
        assertTrue(
            "manifest 必須宣告 REQUEST_INSTALL_PACKAGES 才能由使用者確認後開啟系統安裝器",
            Manifest.permission.REQUEST_INSTALL_PACKAGES in requestedPermissions
        )
    }

    @Test
    fun fileProviderIsConfiguredAndNotExported() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = targetContext.packageManager
        val authority = "${targetContext.packageName}.fileprovider"

        val providerInfo: ProviderInfo? = packageManager.resolveContentProvider(
            authority,
            PackageManager.GET_META_DATA
        )
        assertNotNull(
            "必須設定 FileProvider（authority=${authority}）供匯出分享與已驗證更新 APK 使用",
            providerInfo
        )
        val resolvedProvider = requireNotNull(providerInfo)

        assertFalse(
            "FileProvider 必須設定 android:exported=\"false\"",
            resolvedProvider.exported
        )
        assertTrue(
            "FileProvider 必須允許暫存 URI 讀取授權（grantUriPermissions=true）",
            resolvedProvider.grantUriPermissions
        )
    }
}
