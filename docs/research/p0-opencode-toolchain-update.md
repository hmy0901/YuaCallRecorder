# P0 研究報告：工具鏈、儲存與更新機制

- 專案：YuaCallRecorder（免 Root、免 ADB 的 LINE 通話錄音原生 Android App）
- 文件日期：2026-12-30
- 研究範圍：建置工具鏈、App 私有儲存與匯出、GitHub Release 更新檢查設計、簽章安全
- 本文件性質：**設計與建議**。本次未建立 App 原始碼、Gradle 設定或 GitHub repo，未執行任何推送、上傳或 `git commit`，未修改全域設定或其他專案，也未使用 `sudo`。
- 本機限制：Debian Linux 6.12 x86_64、JDK 17、Android SDK 與 Gradle 快取完整，但**沒有連接實機**；所有「執行期行為」仍需日後在 Samsung Galaxy S25 Ultra 或同等 API 35/36 裝置上驗證。

---

## 0. 結論摘要

| 項目 | P0 建議 | 一句話理由 |
|---|---|---|
| JDK | Temurin 17.0.21.1（`/data/tools/jdk17`） | AGP 8.10.x 與 Gradle 8.11.1 的正式支援版本 |
| Gradle Wrapper | **8.11.1** | 本機已快取，且是 AGP 8.10.1 的最低需求版本，組合最單純 |
| Android Gradle Plugin | **8.10.1** | 本機已快取，支援 `compileSdk 36`，與 JDK 17／Gradle 8.11.1 同期 |
| Kotlin | **2.1.21** | 本機已快取，與 Compose BOM 2025.05.00 同期 |
| Compose Compiler Gradle Plugin | **2.1.21**（與 Kotlin 同版） | Kotlin 2.x 起插件版本必須跟隨 Kotlin |
| Compose BOM | **2025.05.00** | 本機唯一已快取 BOM（對應 Compose UI 1.8.1、Material3 1.3.2） |
| compileSdk／targetSdk | **36／36** | 對應 Android 16 與 S25 Ultra 的 Android 15/16+ 生命週期；`android-36` 已安裝 |
| minSdk | **31**（Android 12） | 針對 S25 Ultra 降低舊版分支；若明確要涵蓋 Android 10/11 研究機，才降為 29 |
| Build Tools | 用 AGP 8.10.1 預設（不手動覆寫；本機 35.0.0／36.0.0 已安裝） | 少一個版本變數；`aapt2` 由 AGP 管理 |
| NDK | **不使用** | P0 為純 Kotlin／Java，無 `.so`、無 ABI 分裂 |
| 儲存 | `noBackupFilesDir/recordings/<uuid>/` + `allowBackup=false` + `dataExtractionRules` | 預設私有、不備份、不上傳 |
| 匯出 | SAF `ACTION_CREATE_DOCUMENT`；分享用 `FileProvider` 僅暴露暫存目錄 | 不需要外部儲存權限，不需 Root／ADB |
| 更新檢查 | 手動檢查 GitHub Releases → 使用者確認下載 → SHA-256＋APK 簽章憑證比對 → 使用者確認後叫起系統安裝器 | 絕不靜默下載、絕不自動安裝 |
| 授權 | **待使用者確認** | 目前倉庫無 `LICENSE`；不擅自套用其他專案授權 |

---

## 1. 建置工具鏈

### 1.1 本機快取盤點（唯讀核查）

已存在且可優先複用的版本：

- Gradle wrapper dists：`8.11.1`、`8.14.4`、`9.3.1`、`9.9.1`
- AGP：`8.7.3`、`8.10.1`、`8.13.2`、`9.1.0`、`9.1.1`
- Kotlin：`2.0.21`、`2.1.21`、`2.2.10`、`2.4.20`
- Compose Compiler Gradle Plugin：`2.1.21`（已確認在 cache）
- Compose BOM：`2025.05.00`（對應 `androidx.compose.ui:ui:1.8.1`、`material3:1.3.2`）
- Android SDK platforms：`android-29`、`android-34`、`android-36`、`android-37.0`
- Build Tools：`34.0.0`、`35.0.0`、`36.0.0`、`37.0.0`

> 快取中另有 `activity-compose:1.10.1`、`lifecycle-runtime-ktx:2.9.4` 等與 2025 年中期同期的 AndroidX 版本，可作為顯式 pin 的候選。**Compose BOM 只管理 Compose 系列套件**，不管理 `activity-compose`、Lifecycle、Core 等版本；這些仍需各自 pin。快取存在不等於所有 transitive dependencies 都完整，首次建置仍應在可連網環境確認一次依賴解析。

### 1.2 主方案版本矩陣

| 元件 | 版本 | 說明 |
|---|---|---|
| JDK | `17`（Temurin `17.0.21.1`） | 編譯與 Gradle 執行都用 JDK 17；Kotlin `jvmTarget`／Java target 設 17 |
| Gradle | `8.11.1` | 以 wrapper 固定，不依賴系統 Gradle |
| AGP | `8.10.1` | `com.android.application` |
| Kotlin Gradle Plugin | `2.1.21` | `org.jetbrains.kotlin.android` |
| Compose Compiler Gradle Plugin | `2.1.21` | `org.jetbrains.kotlin.plugin.compose`；Kotlin 2.x 不再使用 `kotlinCompilerExtensionVersion` |
| Compose BOM | `2025.05.00` | `androidx.compose:compose-bom`；UI／Foundation／Material3 由此 BOM 對齊 |
| compileSdk | `36` | 使用已安裝的 `android-36` 平台 |
| targetSdk | `36` | 對 Android 16 行為模型做正式適配 |
| minSdk | `31` | 見 1.3 節的取捨 |
| Build Tools | AGP 預設 | 不手動覆寫；本機 `35.0.0`、`36.0.0` 均已安裝 |
| NDK／CMake | 不需要 | 純 Kotlin／Java 專案不啟用 `externalNativeBuild` |

**為何選這組，而不是「最新快取」：**

1. **AGP 8.10.1 + Gradle 8.11.1 + JDK 17** 是互相對齊的正式組合：AGP 8.10.x 要求 JDK 17、最低 Gradle 8.11.1，且支援 `compileSdk 36`。不需要為 P0 額外升高 Gradle 或 JDK。
2. **Kotlin 2.1.21 + Compose 插件 2.1.21 + Compose BOM 2025.05.00** 都屬於 2025 年中期同一世代，降低 compiler／runtime metadata 的世代落差。
3. **不選 AGP 8.7.3 + Gradle 8.11.1**：AGP 8.7.x 的 `compileSdk` 上限是 35，而本機沒有 `android-35` 平台；若要 `compileSdk 36` 會落入未正式支援的組合，需要抑制警告，不適合當 P0 基準。改用 `compileSdk 34` 又無法滿足現代 targetSdk 要求。
4. **不選 AGP 9.1.x + Gradle 9.x**：AGP 9.x 牽涉內建 Kotlin 與新 DSL／遷移規則，且與舊世代 Compose BOM 的搭配不是本機既有驗證組合；P0 不需要為升級而升級。
5. **AGP 8.13.2 + Gradle 8.14.4 + Kotlin 2.2.10 + Compose BOM 2025.05.00** 可作為備援方案（全部本機快取），但 BOM 與 Kotlin 世代較不一致，且不提供 P0 必要的新能力，因此列為第二順位，不建議一開始就混搭。

**版本設定示意（僅供日後建立 build 檔參考，本次未寫入）：**

```toml
# gradle/libs.versions.toml（示意）
[versions]
agp = "8.10.1"
kotlin = "2.1.21"
composeBom = "2025.05.00"
activityCompose = "1.10.1"
lifecycle = "2.9.4"

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }

[libraries]
androidx-compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
androidx-activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activityCompose" }
androidx-lifecycle-runtime-ktx = { module = "androidx.lifecycle:lifecycle-runtime-ktx", version.ref = "lifecycle" }
```

```kotlin
// app/build.gradle.kts 關鍵片段（示意）
android {
    namespace = "com.hmy0901.yuacallrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hmy0901.yuacallrecorder"
        minSdk = 31
        targetSdk = 36
        versionCode = 10001
        versionName = "0.1.0-alpha.1"
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" } // 新式寫法可用 kotlin { compilerOptions { ... } }
}
```

本機建置時以環境變數指定工具，不改任何全域檔案：

```bash
JAVA_HOME=/data/tools/jdk17 \
ANDROID_HOME=/data/tools/android-sdk \
./gradlew --version
```

> `sdk.dir` 若需要可放在已列入 `.gitignore` 的 `local.properties`，但不要提交；Gradle wrapper 的發佈檔與 checksum 應在建立 wrapper 時固定。

### 1.3 SDK 版本與 minSdk 取捨

| 設定 | 建議值 | 理由 |
|---|---|---|
| `compileSdk` | `36` | 本機已安裝 `android-36`；AGP 8.10.1 正式支援；可存取 Android 16 API。`android-37.0` 屬於更新／預覽世代，P0 不需要，也不應為了「最新」而升 AGP。 |
| `targetSdk` | `36` | 目標裝置為 S25 Ultra（Android 15/16+）；以 API 36 行為模型開發與測試，避免日後才處理 Android 16 的相容性。 |
| `minSdk` | **31（Android 12）** | 目標裝置遠高於此版本；API 31 已具備 `AudioPlaybackCapture`、明確的 `PendingIntent` mutability、較完整的 foreground service／媒體投影模型，可減少舊版分支與測試面積。 |

**關於 API 29（Android 10）：**

- `AudioPlaybackCaptureConfiguration` 與 `AudioPlaybackCapture` 確實從 **API 29** 才存在，因此若產品定位要涵蓋 Android 10/11 舊機，`minSdk = 29` 是技術下限，且本設計的 SAF、App 私有儲存、`noBackupFilesDir` 在 API 29 也能運作。
- 但 API 29 沒有 API 30 才引入的 `foregroundServiceType="microphone"` 模型，API 29–33 到 API 34 的 foreground service 權限與前景限制需要更多版本分支；且 LINE 通話音訊能否被 `AudioPlaybackCapture` 取得，取決於 LINE 的音訊 usage 與 `allowAudioPlaybackCapture` 設定，**降 minSdk 不會提高捕獲成功率**。
- 因此預設建議 `minSdk = 31`；只有在使用者明確要求 Android 10/11 支援，且願意增加一組舊機測試矩陣時，才調整為 29。無論選 29 或 31，都不需要 `READ/WRITE_EXTERNAL_STORAGE` 或 `MANAGE_EXTERNAL_STORAGE`，因為本設計只用 App 私有目錄與 SAF。

**必須保留的現實限制（不因工具鏈而改變）：**

- `AudioPlaybackCapture` 只允許捕獲 `USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN` 等 usage；`USAGE_VOICE_COMMUNICATION` 不在可捕獲範圍，且目標 App 可宣告 `allowAudioPlaybackCapture=false`。
- 若 LINE 以 `USAGE_VOICE_COMMUNICATION` 播放通話語音或拒絕捕獲，`playback.wav` 可能為空或不可用。此時必須在 manifest 記錄 `unavailable`／`failed` 與原因碼，**不可拿麥克風回錄假裝成對方音軌，也不可標示為成功**。
- 在 Android 14（API 34）以上使用 `MediaProjection`／麥克風 foreground service 時，需對應的 `foregroundServiceType`、`FOREGROUND_SERVICE_MEDIA_PROJECTION`／`FOREGROUND_SERVICE_MICROPHONE` 權限與使用者逐次同意；Android 15/16 又有更嚴格的前景服務啟動順序與 `MediaProjection.Callback` 要求。這是後續原型實作與實機測試項目，不應以已 Root、ADB 或隱藏 API 繞過。

### 1.4 `applicationId`、`versionName`、`versionCode` 命名合規性

| 欄位 | 值 | 合規性結論 |
|---|---|---|
| `applicationId` | `com.hmy0901.yuacallrecorder` | **合規**。三段式反向網域格式、全小寫、每段以字母開頭、僅含字母／數字、無 Java 保留字。總長度 27 字元，遠低於限制。唯一性需自行確保（它不是 Android 自動驗證的項目；一旦公開發布不可再更改）。 |
| `versionName` | `0.1.0-alpha.1` | **合規**。符合 SemVer 2.0.0（主.次.修補 + `-alpha.1` 預發布識別碼）；Android 對 `versionName` 只視為顯示字串，格式合法。GitHub tag 建議用 `v0.1.0-alpha.1`，App 解析時只剝除開頭一個 `v`，不可改變本體。 |
| `versionCode` | `10001` | **合規**。正整數、32-bit 有符號整數範圍內，且遠低於 Google Play 上限 2,100,000,000。新 App 的第一個版本可從 10001 起算；但之後每次發布必須嚴格遞增且不可重用。 |

**建議的 `versionCode` 映射（非 Android 強制，只是讓 10001 有可延續的規則）：**

```text
base = major * 1_000_000 + minor * 10_000 + patch * 100
slot：alpha.N = N（1..29）
      beta.N  = 30 + N（31..59）
      rc.N    = 60 + N（61..89）
      stable  = 99
versionCode = base + slot
```

| 版本 | `versionCode` |
|---|---:|
| `0.1.0-alpha.1` | `10000 + 1 = 10001` |
| `0.1.0-alpha.2` | `10002` |
| `0.1.0-beta.1` | `10031` |
| `0.1.0-rc.1` | `10061` |
| `0.1.0` | `10099` |
| `0.1.1-alpha.1` | `10101`（大於 0.1.0 的 10099） |
| `0.2.0-alpha.1` | `20001` |

此映射在同一 pre-release 階段最多容納 29 個編號；若預期會超過，應在第一次發布前改定映射並固定下來。**`versionCode` 只負責安裝升級順序，不能拿來做更新比較的替代品**；更新檢查仍必須比較 SemVer。

其他命名注意：

- `namespace` 可與 `applicationId` 同為 `com.hmy0901.yuacallrecorder`，避免 R 類別與 BuildConfig 混淆。
- 不要在正式發布通道使用 `applicationIdSuffix`（例如 `.debug`）；不同 applicationId 會被 Android 視為不同 App，無法直接覆蓋更新，FileProvider authority 也必須同步調整。P0 本機 debug 若加 suffix，要明確標示不可升級到正式版。
- 未來版本若升到 `0.1.0-alpha.10`，SemVer 上大於 `alpha.2`，但字串字典序不是；更新比較必須用數值比較（見第 3 節）。

### 1.5 純 Kotlin 的優勢與未來 `arm64-v8a` 注意事項

**P0 不引入原生 NDK 的優勢：**

- 無 `CMakeLists.txt`、無 `externalNativeBuild`、無 JNI 介面與 `.so` 封裝，Android 15/16 的 16 KB page size 相容性問題在 P0 不存在。
- APK 只有 DEX，無 ABI split，單一 APK 可同時跑在 S25 Ultra（`arm64-v8a`）與常見 x86_64 模擬器；不需維護 `abiFilters` 或 `splits.abi`。
- 建置更快、產物更小、攻擊面更少，也不用綁定 NDK／CMake 版本。
- 音訊擷取本身（`AudioRecord`、`AudioFormat`、`MediaProjection`）、WAV 寫入、SAF、FileProvider、SemVer 比較都可在 Kotlin／Android SDK 內完成；P0 沒有非用 C/C++ 不可的音訊處理需求。
- 仍需注意 Kotlin/Java heap、音訊緩衝區大小與背景執行限制；「純 Kotlin」不等於可以繞過 Android 的背景限制。

**若未來加入原生音訊處理（例如降噪、Opus 編碼、原生重採樣）：**

- S25 Ultra 為 `arm64-v8a`；第一階段只需建置 `arm64-v8a`，可避免打包用不到的 ABI。若仍要支援模擬器，另加 `x86_64`；若支援舊 32-bit 機，才加 `armeabi-v7a`。
- Android 15 起裝置可能採用 16 KB memory page；原生 `.so` 必須以 16 KB 頁面大小相容方式連結與對齊（新 NDK／AGP 已逐步預設處理；仍需在建置後用 `zipalign -c -P 16`、`apksigner` 與實機驗證）。不要沿用老舊的 `-Wl,-z,max-page-size=4096` 設定。
- 本機已有 NDK `29.0.14206865` 與 CMake `3.22.1`，但 P0 不應為了「已安裝」而啟用；等有明確效能／函式庫需求再引入，並單獨做 ABI、16 KB 對齊與 arm64 實機驗證。
- 若未來同時提供 `arm64-v8a` 與其他 ABI，GitHub Release 要嘛提供 universal APK（內含多 ABI），要嘛提供明確命名的 ABI APK 並在更新器中選取；P0 的更新器設計先以單一 universal APK 為前提。

---

## 2. App 私有儲存、WAV/PCM 診斷音軌與 SAF 匯出架構

### 2.1 設計原則

1. **預設私有、預設不分享、預設不上傳**：錄音只寫入 App 的 `noBackupFilesDir`；不建立外部儲存檔案、不自動同步、不加入任何上傳或分析 SDK。
2. **不自動備份**：`allowBackup="false"`、`dataExtractionRules`、`fullBackupContent="false"` 多層並用；敏感資料一律不放 `filesDir` 或 `shared_prefs`。
3. **狀態誠實**：麥克風與播放音軌各自有明確狀態；磁碟不足、寫入失敗、使用者中斷、播放捕獲不支援，都要反映在資料模型與 UI，不可產生「成功」假紀錄。
4. **最小權限**：不需要外部儲存權限；Root／ADB 完全不需要。網路權限只用於使用者主動觸發的更新檢查（且下載錄音以外的獨立流程）。

### 2.2 目錄佈局

```text
<app data>/noBackupFilesDir/
├── recordings/
│   ├── .inprogress-<sessionUuid>/
│   │   ├── mic.wav.part
│   │   ├── playback.wav.part
│   │   └── manifest.json.tmp
│   └── <sessionUuid>/
│       ├── manifest.json
│       ├── mic.wav
│       └── playback.wav          # 若捕獲不可用，可能不存在，且 manifest 會註明

<app cache>/cacheDir/
├── exports/<randomId>.wav|zip    # 僅供 FileProvider 分享的暫存副本
└── updates/<version>.apk.part    # 更新下載，驗證失敗即刪除
```

- **使用 `context.noBackupFilesDir` 而非 `filesDir`**：`noBackupFilesDir` 不納入 Auto Backup；`filesDir` 即使設定排除，仍較容易因未來新增檔案而誤備份。若需要在 `filesDir` 放非敏感設定，應另訂白名單並保持錄音不在其中。
- `cacheDir` 可能被系統清理，不放唯一副本；分享用的 `exports/` 是衍生副本，原始錄音仍在 `noBackupFilesDir/recordings/`。
- App 被解除安裝時，私有目錄會移除；但已透過 SAF 或分享匯出到其他 App／位置／雲端的副本**不會**被移除，UI 應提示使用者。
- 本設計依賴 Android 的 App sandbox 與裝置檔案型加密（FBE）；P0 不在 App 層額外加密 WAV。若有更高威脅模型（例如裝置解鎖狀態下的惡意備份或取證），再另外設計 App 層加密與金鑰管理，不在本次範圍假裝已具備。

### 2.3 備份排除設定

```xml
<!-- AndroidManifest.xml（示意） -->
<application
    android:allowBackup="false"
    android:fullBackupContent="false"
    android:dataExtractionRules="@xml/data_extraction_rules"
    android:usesCleartextTraffic="false"
    ...>
</application>
```

```xml
<!-- res/xml/data_extraction_rules.xml（Android 12+；本方案 minSdk 31，皆適用） -->
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="root" path="." />
        <exclude domain="file" path="." />
        <exclude domain="database" path="." />
        <exclude domain="sharedpref" path="." />
        <exclude domain="external" path="." />
    </cloud-backup>
    <device-transfer>
        <exclude domain="root" path="." />
        <exclude domain="file" path="." />
        <exclude domain="database" path="." />
        <exclude domain="sharedpref" path="." />
        <exclude domain="external" path="." />
    </device-transfer>
</data-extraction-rules>
```

- `android:allowBackup="false"` 關閉備份參與；但在 Android 12+ 與不同 OEM 的裝置到裝置轉移（D2D）行為不應只靠單一開關，因此同時用 `dataExtractionRules` 明確排除 `cloud-backup` 與 `device-transfer`，並把錄音放入 `noBackupFilesDir` 做第三層保險。
- `android:fullBackupContent="false"` 是舊版備份機制的保險；本方案 minSdk 31 時主要由 `dataExtractionRules` 生效。
- `usesCleartextTraffic="false"` 讓任何誤加的 HTTP 呼叫預設失敗，也符合更新檢查僅用 HTTPS 的原則。

### 2.4 WAV/PCM 音軌設計

診斷模式一次錄音最多產生兩個獨立 WAV，不預設混音；混音只做為「明確的匯出衍生檔」，不可反過來取代原始音軌。

| 音軌 | 來源 | 建議格式 | 備註 |
|---|---|---|---|
| `mic.wav` | `AudioRecord`（麥克風） | PCM 16-bit little-endian、單聲道；保留來源採樣率（例如 16 kHz 或 48 kHz，取決於 `AudioRecord` 可用設定） | 只代表麥克風收到的聲音（主要為本機端）；不保證含對方聲音 |
| `playback.wav` | `AudioPlaybackCapture` + `AudioRecord`（需 `MediaProjection` 同意） | PCM 16-bit little-endian；盡量保留來源採樣率與聲道數（例如 48 kHz、stereo；以 `AudioRecord.getSampleRate()`／`getChannelCount()` 實測為準） | 只有可捕獲的音訊才有資料；LINE 若使用 voice communication 或禁止捕獲，此軌可能 `unavailable` |

- WAV 採標準 RIFF/WAVE、format tag 1（PCM）、`pcm_s16le`。不要把 float PCM 直接當 PCM16 寫入；若日後要支援 float，需明確用 WAVE_FORMAT_IEEE_FLOAT 並更新 manifest 的編碼欄位。
- 每條軌的實際格式（sampleRate、channelCount、bitsPerSample）以音訊來源回報值為準，**不要硬編碼假設 48 kHz**；JSON 要記錄實際值。
- 單一 WAV 的 RIFF 區塊尺寸是 32-bit，實務上約 4 GiB 上限；錄音器需在接近上限前（例如 3.5 GiB）分段或停止並標示原因，不可讓尺寸溢位。
- 兩個音軌要用單調時鐘對齊：各自記錄第一幀的 `SystemClock.elapsedRealtimeNanos()`，在 manifest 轉成相對於工作階段開始的 `startOffsetMs`；不要用牆上時鐘做音訊對齊。牆上時間（UTC ISO-8601）只用於顯示與檔名中繼資料。
- 診斷模式應是**明確開啟的設定**（P0 可在 debug／內部建置預設開啟，正式版預設關閉），UI 需顯示目前正在擷取哪些來源；不可默默在背景錄製。

**WAV 寫入流程（避免產生損壞卻宣稱成功的檔案）：**

1. 開始前建立 `.inprogress-<uuid>/`，以暫存副檔名 `.wav.part` 開啟輸出。
2. 先寫 44-byte placeholder header，之後邊錄邊寫 PCM 資料；以 `RandomAccessFile` 或等價方式週期性回填 RIFF/data chunk 長度（例如每 5 秒 checkpoint，並 `fd.sync()` 一次）。
3. 正常停止時：停止 `AudioRecord` → 寫完剩餘資料 → 回填最終 header（`dataBytes`、`riffSize`）→ flush／`sync` → 關閉。
4. 將 `manifest.json.tmp` 寫入並 `sync`，再原子 rename 為 `manifest.json`；最後把整個 `.inprogress-<uuid>/` 目錄原子 rename 成 `recordings/<uuid>/`（同一檔案系統）。
5. 啟動時的復原掃描：若看到殘留的 `.inprogress-*`，只能盡力回填已知長度並標記為 `partial`／`recovered`，或隔離為損壞；**絕不可自動標成 `complete`**。
6. Header 回填或 rename 失敗（例如磁碟已滿）時，保留可讀的原始 `.part` 並記錄錯誤狀態；不可把沒有合法 header 的檔案放進「已完成」清單。

**WAV 與空間估算：**

```text
每秒位元組 = 取樣率(Hz) × 聲道數 × (位元深度 / 8)
每分鐘 MB = 每秒位元組 × 60 / 1,000,000
```

| 情境 | 每秒 | 每分鐘 |
|---|---:|---:|
| mic：16 kHz、mono、PCM16 | 32,000 B/s | 1.92 MB/分鐘 |
| mic：48 kHz、mono、PCM16 | 96,000 B/s | 5.76 MB/分鐘 |
| playback：48 kHz、stereo、PCM16 | 192,000 B/s | 11.52 MB/分鐘 |
| 合計（16k mono + 48k stereo） | 224,000 B/s | 13.44 MB/分鐘 |
| 合計（48k mono + 48k stereo） | 288,000 B/s | 17.28 MB/分鐘 |

### 2.5 `manifest.json` 中繼資料

每個工作階段一份 manifest，欄位以診斷與復原所需為限，**不記錄未必要個資**。建議範例：

```json
{
  "schemaVersion": 1,
  "sessionId": "7f0c1a52-3de1-4a5f-9c7e-1b2c3d4e5f60",
  "appVersion": "0.1.0-alpha.1",
  "buildType": "debug",
  "status": "partial",
  "startedAt": "2026-12-30T10:00:00Z",
  "endedAt": "2026-12-30T10:01:23Z",
  "durationMs": 83000,
  "failureCode": "PLAYBACK_CAPTURE_UNAVAILABLE",
  "tracks": [
    {
      "id": "mic",
      "file": "mic.wav",
      "source": "AudioRecord",
      "encoding": "pcm_s16le",
      "sampleRateHz": 16000,
      "channels": 1,
      "bitsPerSample": 16,
      "startOffsetMs": 0,
      "dataBytes": 2656000,
      "durationMs": 83000,
      "status": "complete",
      "sha256": "<64 位小寫十六進位>"
    },
    {
      "id": "playback",
      "file": null,
      "source": "AudioPlaybackCapture",
      "encoding": "pcm_s16le",
      "sampleRateHz": 48000,
      "channels": 2,
      "bitsPerSample": 16,
      "startOffsetMs": 12,
      "dataBytes": 0,
      "durationMs": 0,
      "status": "unavailable",
      "errorCode": "USAGE_NOT_CAPTURABLE_OR_OPTED_OUT"
    }
  ]
}
```

- 建議 `status` 值：`complete`（所有要求的音軌都完成並成功提交）、`partial`（有可用音軌但至少一個要求音軌失敗／中斷／不可捕獲）、`failed`（無有效音軌）。必要時另有裝置端復原標記，不要與 `complete` 混用。
- `failureCode`／`errorCode` 用固定列舉字串（例如 `INSUFFICIENT_STORAGE`、`WRITE_IO_ERROR`、`USER_STOPPED`、`PLAYBACK_CAPTURE_UNAVAILABLE`、`MEDIA_PROJECTION_DENIED`、`WAV_FINALIZE_FAILED`），**不要塞入例外堆疊或檔案路徑**。
- **禁止欄位**：聯絡人姓名、電話號碼、LINE ID／聊天室名稱、通知內容、訊息文字、帳號 email、廣告 ID、IMEI／序號、SSID、完整裝置型號清單、原始 logcat、未遮罩的檔案系統路徑。P0 也不需要記錄音訊內容的轉錄文字。
- `sessionId` 用隨機 UUID；檔名只用 UUID 與固定名稱（`mic.wav`、`playback.wav`、`manifest.json`），不把聯絡人或日期以外的個資放進檔名。若需要顯示用標題，存於 UI 顯示層或由日期時間產生，不從通訊錄查詢。
- Log 只能用事件碼與非敏感計數（例如「track=mic status=complete bytes=…」）；不要 `Log.d` 整份 manifest、URI、音訊資料或例外中的檔案內容。P0 不接入 crash reporting／analytics SDK；若日後加入，需先做日誌去識別化與使用者同意。

### 2.6 磁碟空間不足與寫入失敗：不可假成功

**開始前檢查：**

- 以 `StatFs(noBackupFilesDir.path).availableBytes` 取得可用空間；保留至少 **64 MiB** 安全邊界，另加至少 60 秒的預估寫入量（依實際取樣率／聲道計算）。例如合計 224,000 B/s 時，啟動門檻為 `64 MiB + 13.44 MB`。
- 空間不足時拒絕啟動並顯示明確訊息；不可只寫 0 byte 檔就建立「成功」紀錄。
- 開始下載更新前也採相同原則：檢查 APK 大小 + 安全邊界，避免下載把私有儲存或 cache 塞滿。

**錄音中監控：**

- 每次 WAV checkpoint 時同時檢查可用空間；低於保留門檻或不足以再寫入約 60 秒資料時，主動停止兩個音軌，走正常 finalize 流程，manifest 標成 `partial` 且 `failureCode = INSUFFICIENT_STORAGE`。
- **仍要處理 `ENOSPC`／`EIO`**：`StatFs` 是估計值，檔案系統保留區塊、配額、並行寫入皆可能讓實際 write 失敗。任何 `IOException` 都必須捕捉，停止錄音、釋放 `AudioRecord`，不得吞掉例外後回報成功。
- 若因空間不足導致 WAV header 無法回填，manifest 需標 `status = failed` 或 `partial` 並明確指出 `WAV_FINALIZE_FAILED`；UI 不可把損壞檔呈現為可播放的完整錄音。

**UI／資料模型：**

- 建議用密封型別表達結果，例如 `RecordingResult.Complete`、`Partial(reason)`、`Failure(reason)`；只有 `Complete` 可顯示「錄音完成」，`Partial` 顯示「部分音軌」與原因，`Failure` 顯示失敗。
- `playback.wav` 不存在是合法狀態（例如 LINE 不可捕獲），但必須是 manifest 明示的 `unavailable`，不可用空白檔或靜音檔冒充成功。

### 2.7 SAF 匯出（`ACTION_CREATE_DOCUMENT`）

**單一 WAV：**

- 使用 `ActivityResultContracts.CreateDocument("audio/wav")`（底層即 `ACTION_CREATE_DOCUMENT`，自動加 `CATEGORY_OPENABLE` 與 `EXTRA_TITLE`）。
- 預設檔名為固定前綴＋時間戳，例如 `YuaCallRecorder_20261230_100000_mic.wav`；不要放聯絡人姓名。`ACTION_CREATE_DOCUMENT` 若目標檔已存在，由系統文件選擇器顯示覆寫確認，App 不自行覆寫任意路徑。
- 使用者選定目的地後，取得 `content://` URI；以 `contentResolver.openOutputStream(uri, "w")` 串流複製原始 WAV，關閉串流並檢查錯誤。**取消選擇（`uri == null`）不是成功**，不可顯示「已匯出」。
- 匯出是複製，不是搬移；原始檔仍留在 App 私有目錄，除非使用者另外執行刪除。

**診斷包（兩個音軌 + manifest）：**

- 建議 P0 以單一 `.zip` 提供完整診斷包（內含 `mic.wav`、`playback.wav`（若存在）、`manifest.json`），使用 `CreateDocument("application/zip")`；若使用者只要單一可播放音軌，再提供「匯出 mic.wav」／「匯出 playback.wav」的選項。單一 WAV 的 MIME 用 `audio/wav`。
- 不把 ZIP 當成唯一原始備份；ZIP 只是衍生封裝，原始分軌仍在私有目錄。
- 匯出前確認檔案處於已 finalize 狀態；不要把 `.wav.part` 或 `.inprogress` 目錄內容當完整檔匯出。`partial` 工作階段可匯出，但檔名或 UI 需標示 `partial`，不可包裝成完整錄音。
- SAF 不需要 `READ/WRITE_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE` 或 Root；不需要使用者手動開資料夾權限（`ACTION_CREATE_DOCUMENT` 是逐檔授權）。

**流程示意（Kotlin 概念）：**

```kotlin
val createDoc = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/zip")
) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult // 使用者取消
    viewModel.exportDiagnosticBundle(uri) // IO 失敗要回報失敗，不可樂觀顯示成功
}
// 由明確的使用者按鈕觸發
createDoc.launch("YuaCallRecorder_${timestamp}.zip")
```

### 2.8 `FileProvider` 與系統分享

**Manifest／路徑設定：**

```xml
<provider
    android:name="androidx.core.content.FileProvider"
    android:authorities="${applicationId}.fileprovider"
    android:exported="false"
    android:grantUriPermissions="true">
    <meta-data
        android:name="android.support.FILE_PROVIDER_PATHS"
        android:resource="@xml/file_paths" />
</provider>
```

```xml
<!-- res/xml/file_paths.xml（只暴露暫存子目錄，不暴露整個 filesDir） -->
<paths>
    <cache-path name="exports" path="exports/" />
    <cache-path name="updates" path="updates/" />
</paths>
```

**分享流程：**

1. 使用者明確點「分享」後，才把要分享的 WAV 或 ZIP 複製到 `cacheDir/exports/<randomId>.<ext>`，不要直接以 `<files-path>` 暴露 `noBackupFilesDir/recordings/` 整棵目錄。
2. 以 `FileProvider.getUriForFile(context, "${applicationId}.fileprovider", tempFile)` 取得 URI。
3. 建構 `Intent(Intent.ACTION_SEND)`：
   - `type = "audio/wav"` 或 `"application/zip"`；
   - `putExtra(Intent.EXTRA_STREAM, uri)`；
   - `addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)`（唯讀，不給寫入）；
   - 設定 `clipData = ClipData.newUri(contentResolver, "YuaCallRecorder export", uri)`，確保 URI 權限可隨 chooser 傳遞；
   - 用 `Intent.createChooser(...)` 讓使用者選接收 App，不指定或探測其他 App。
4. 接收 App 需要時間讀取，**不可在 chooser 一返回就立刻刪除暫存檔**。建議在下次啟動或超過 24 小時後清除 `cacheDir/exports/` 內的殘留檔；也可在確認分享完成後的非同步清理流程中處理。暫存檔名不含個資。
5. `FileProvider` 為 `exported="false"`、只授權單一 URI；不新增 `android:sharedUserId`，不提供給未經使用者選擇的 App，也不開放目錄瀏覽。`FileProvider` 只用於分享與（見第 3 節）安裝更新，不用於外部任意讀取。

### 2.9 刪除：二次確認與失敗處理

- **入口與確認**：刪除按鈕先顯示第一層影響說明，再要求明確按下破壞性確認（例如「永久刪除此工作階段」）；取消為預設焦點。批次刪除或「清除全部」需第二次確認，並顯示受影響筆數／預估大小。不可用倒數自動確認，也不可把刪除與分享放在同一個一鍵動作。
- **不可刪除進行中的工作階段**：先要求停止錄音並完成 finalize，才能刪除；避免刪到仍開啟的 file descriptor。
- **實作順序**：停止相關播放器 → 遞迴刪除 `recordings/<uuid>/` → 只有全部成功才從清單／索引移除。任何 `IOException` 都要保留項目並顯示「刪除失敗，檔案可能仍存在」，不可先移除 UI 再默默失敗。
- **誠實說明安全性**：Android 快閃儲存有 wear leveling 與檔案系統日誌，「覆寫」不保證可安全抹除；UI 只宣稱「已從 App 移除」，不要宣稱「不可復原的軍規抹除」。Root／ADB 不需要也不應該用來做刪除。
- **匯出副本**：SAF 目的地、分享接收 App 或雲端硬碟上的副本不受 App 刪除控制；確認對話框要提醒使用者自行處理已匯出副本。
- 解除安裝 App 會移除私有目錄，但不會移除已匯出副本；若使用者的威脅模型要求「刪除後不可留存」，需在產品層另行設計加密與金鑰銷毀，不列入 P0 假設。

### 2.10 權限原則（與儲存／捕獲相關）

| 權限 | 是否需要 | 說明 |
|---|---|---|
| `RECORD_AUDIO` | 需要（執行期） | 麥克風；播放捕獲的 `AudioRecord` 也需要 |
| `FOREGROUND_SERVICE` | 需要 | 長時間擷取需前景服務與通知 |
| `FOREGROUND_SERVICE_MICROPHONE` | API 34+ 需要 | 使用麥克風的前景服務類型 |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | API 34+ 需要 | 使用 `MediaProjection`（播放捕獲）的前景服務類型 |
| `POST_NOTIFICATIONS` | API 33+（執行期） | 顯示前景服務通知；不給也需讓使用者知道狀態 |
| `INTERNET` | 僅更新檢查需要 | 若 P0 完全不啟用更新檢查，可不宣告；一旦啟用，App 只做使用者主動的 HTTPS 更新請求，不傳錄音 |
| `REQUEST_INSTALL_PACKAGES` | 更新安裝需要 | Special app access，需使用者在系統設定手動授權，見第 3 節 |
| `READ/WRITE_EXTERNAL_STORAGE` | **不需要** | App 私有目錄 + SAF 即可 |
| `MANAGE_EXTERNAL_STORAGE` | **不需要** | 不應為了匯出而申請 |
| `READ_PHONE_STATE`、`READ_CONTACTS`、`READ_CALL_LOG`、`SYSTEM_ALERT_WINDOW` | **不需要** | P0 不應申請；避免不必要的權限與隱私風險 |

> 麥克風與 `MediaProjection` 的授權／前景服務流程必須由使用者手動同意；App 不得以 Root、ADB、無障礙服務或隱藏 API 繞過。網路權限存在時，需在程式架構上把更新模組與錄音模組隔離，錄音流程不得持有上傳能力；「預設不上傳」是程式與網路行為的保證，不只是文案。

---

## 3. GitHub Release 更新檢查設計（僅設計文件）

> **本次不建立遠端 repo、不推送、不上傳任何 APK，也不呼叫 GitHub API。** 以下 `<OWNER>/<REPO>` 均為佔位符；待使用者建立公開 repo 並提供位址後才可設定。

### 3.1 範圍、信任錨點與非目標

- **P0 更新器僅手動觸發**：使用者按下「檢查更新」才連網；不加入啟動自動檢查、背景排程、自動下載或自動安裝。若未來要加自動「檢查」，仍不可自動下載／安裝，且需另外取得同意。
- **信任錨點**：App 內建（compiled-in）的 **release 簽章憑證 SHA-256 digest**，以及既有安裝的 `applicationId` 與 `versionCode`。GitHub HTTPS 與 API 資料只用來發現版本與下載，不單獨作為信任來源。
- **不內嵌 GitHub token**、不使用 OAuth、不存取私有 repo。API 僅使用公開端點；需設定 User-Agent、逾時、重試上限與速率限制處理。
- 非目標：不實作 diff 更新、不繞過 Google Play／Samsung 系統更新、不自動授予「安裝未知來源」權限、不嘗試靜默安裝（`PackageInstaller` 也必須由使用者確認，P0 直接使用系統安裝器）。

**整體流程：**

```text
[使用者按「檢查更新」]
        │ HTTPS GET 公開 Releases 資料
        ▼
SemVer 比較 + 通道過濾 + 選擇資產與 update-manifest.json
        │ 僅在確認有較新版本後顯示版本／大小／說明／「下載」按鈕
        ▼
[使用者按「下載」] ── 未按就不下載 ──► 取消／拒絕即結束
        │ 下載到 cacheDir/updates/*.apk.part，顯示進度並可取消
        ▼
下載完成：大小＋SHA-256＋封裝／簽章憑證 digest＋applicationId/versionCode/debuggable 驗證
        │ 任一失敗：刪檔、顯示原因、不得啟動安裝器
        ▼
[使用者按「安裝更新」]
        │ 需要「安裝未知來源 App」權限？→ 開系統設定讓使用者手動開啟；回來重新檢查
        ▼
系統安裝器（ACTION_VIEW + FileProvider content URI）→ 最終仍由使用者按下安裝
        │
        ▼
返回 App 後重新查詢版本；使用者取消則保有目前版本
```

### 3.2 SemVer 與 prerelease 比較邏輯

目前版本：`0.1.0-alpha.1`。正規化規則：

1. 只接受標準 SemVer：`MAJOR.MINOR.PATCH[-PRERELEASE][+BUILD]`；`MAJOR/MINOR/PATCH` 為非負整數且不可有前導零（`0` 除外）。GitHub tag 只允許剝除一個開頭 `v`（`v0.1.0-alpha.1` → `0.1.0-alpha.1`）；其他前綴、空白、簡寫一律拒絕，不猜測。
2. 比較優先序：`MAJOR` → `MINOR` → `PATCH`，皆以整數比較；`+BUILD` metadata **不參與先後比較**（只用來對應精確 tag／紀錄，不因 build metadata 不同而提示更新）。
3. 沒有 prerelease 的版本 **高於** 同核心版本的任何 prerelease（`0.1.0 > 0.1.0-rc.1`）。
4. 兩者都有 prerelease 時，以 `.` 分割識別碼並由左至右比較：
   - 兩段都純數字：以整數比較（`alpha.2 < alpha.10`），且純數字識別碼低於非數字識別碼；
   - 非數字：ASCII 字典序比較（大小寫敏感，維持 SemVer 定義）；
   - 前面全部相同、其中一側先結束：識別碼較少者較低（`alpha < alpha.1`）。
5. 範例排序：

```text
0.1.0-alpha.1
  < 0.1.0-alpha.2
  < 0.1.0-alpha.10
  < 0.1.0-alpha.beta
  < 0.1.0-beta
  < 0.1.0-beta.2
  < 0.1.0-beta.11
  < 0.1.0-rc.1
  < 0.1.0
  < 0.1.1-alpha.1
  < 0.1.1
  < 0.2.0-alpha.1
  < 1.0.0-alpha.1
  < 1.0.0
```

以目前 `0.1.0-alpha.1` 為例：

| 遠端版本 | 是否大於目前 | 說明 |
|---|---|---|
| `0.1.0-alpha.1` | 否 | 相同版本；即使 build metadata 不同也不更新 |
| `0.1.0-alpha.2` | 是 | 同核心的後續 alpha |
| `0.1.0-beta.1` | 是 | beta 高於 alpha |
| `0.1.0` | 是 | 正式版高於 prerelease |
| `0.0.9` | 否 | 較舊 |
| `0.1.0-alpha.1+meta` | 否（優先序相同） | build metadata 不影響排序 |

**通道策略：**

- GitHub `/releases/latest` 會忽略 prerelease 與 draft；本 App 目前本身是 prerelease，P0 需改用 releases 清單端點（或等價的公開查詢），過濾 `draft == false`，再以 SemVer 選出**最高且大於目前版本**的合格版本，不依賴 `published_at` 排序（避免維護分支的舊版補丁被誤判為最新）。
- 過濾規則：`tag_name` 去 `v` 後必須是嚴格 SemVer；`prerelease` 欄位必須與 SemVer 是否含 prerelease 一致（不一致就拒絕該 release，避免把 prerelease 誤當穩定版）。
- **P0 alpha 期間**：允許 prerelease 更新，UI 明確標示「預發布通道」；不可把 alpha 偽裝成穩定版。
- **未來轉正式版後**：預設只提示穩定版；使用者可在設定明確開啟「包含預發布版本」。穩定期使用者不會被推播 `0.2.0-alpha.1`，除非自行 opt-in。
- 不快取或使用 `versionCode` 排序 API 回傳清單；`versionCode` 只用於「下載後是否可安裝升級」的驗證與 Android 安裝順序。

### 3.3 Release 資產與 `update-manifest.json`

每個 release 建議固定提供：

| 資產 | 用途 |
|---|---|
| `YuaCallRecorder-<version>.apk` | 實際 APK（P0 單一 universal APK；無原生 `.so`） |
| `update-manifest.json` | 版本、versionCode、APK 檔名、大小、SHA-256、簽章憑證 SHA-256、通道等中繼資料 |
| `SHA256SUMS.txt`（可選） | 給離線／人工核對；App 以 `update-manifest.json` 為主要來源，兩者可交叉比對但不可互相取代簽章驗證 |

```json
{
  "schema": 1,
  "version": "0.1.0-alpha.2",
  "versionCode": 10002,
  "tag": "v0.1.0-alpha.2",
  "prerelease": true,
  "minSdk": 31,
  "publishedAt": "2026-12-31T00:00:00Z",
  "releaseNotesUrl": "https://github.com/<OWNER>/<REPO>/releases/tag/v0.1.0-alpha.2",
  "apk": {
    "name": "YuaCallRecorder-0.1.0-alpha.2.apk",
    "sizeBytes": 12345678,
    "sha256": "<64 位小寫十六進位>",
    "signerCertSha256": "<64 位小寫十六進位，DER 憑證的 SHA-256>"
  }
}
```

- 檔名與 tag 必須一致，避免多個資產被混淆；App 只接受 manifest 中指定且符合命名規則的資產，並限制下載大小上限（例如 200 MiB）與重新導向次數。
- `signerCertSha256` 的定義要固定並寫進 release 流程：**APK 簽章憑證 DER 編碼的 SHA-256，小寫 hex（64 字元）**。不要一會兒用憑證指紋、一會兒用公鑰 digest、一會兒用 base64，否則會出現「明明同金鑰卻比對失敗」。
- manifest 本身由 GitHub release 提供；即使 GitHub 帳號或 release 遭竄改，攻擊者若沒有 release 私鑰也無法產生可通過憑證 pin 的 APK。進階強化可在 CI 以 release key 對 manifest 做分離簽章，App 以內嵌憑證驗簽；這是 P1 可加項，**P0 的必要條件是 APK 簽章憑證 pin 與下載後 APK 驗簽**。
- Release 產生順序：先完成最終 APK → 計算大小／SHA-256／簽章憑證 digest → 產生 manifest → 上傳 APK、manifest（非由本次工作執行；本次不建立 repo、不上傳）→ 確認 release 的 `prerelease` 旗標與 SemVer 一致。

### 3.4 下載前／安裝前的檢查關卡

| 階段 | 檢查項目 | 方法與失敗處理 |
|---|---|---|
| **下載前（中繼資料）** | tag／版本格式、`prerelease` 一致性、通道、`remote > current` | 嚴格 SemVer 比較；不合格就不顯示更新、不下載 |
| 下載前 | `apk.signerCertSha256 == 內嵌 pin` | 字串正規化後常數時間比較；不符即拒絕。**此時尚未取得 APK bytes，所以只能先檢查 manifest 宣稱值與其他中繼資料，不能假裝已驗過 APK 簽章** |
| 下載前 | `apk.sha256` 為 64 位 hex、大小在合理上限、檔名合法、裝置可用空間足夠 | 不合格／空間不足則不啟動下載，顯示原因 |
| **下載後（安裝前）** | APK 檔案大小、SHA-256 | 串流下載到 `.apk.part`，完成後重新以串流計算 SHA-256，與 manifest 比對；不符即刪檔 |
| 下載後 | APK 確實可解析、`applicationId` 相同、`versionCode` 大於已安裝版本、且與 manifest 一致、`debuggable == false`（正式通道） | 以 `PackageManager.getPackageArchiveInfo()`（API 28+，帶 `GET_SIGNING_CERTIFICATES`）及／或 `apksig` 檢查；解析失敗、欄位不符即拒絕 |
| 下載後 | APK 簽章憑證 digest 與 pin、manifest、**目前安裝 App 的簽章憑證**一致 | 用 `PackageInfo.signingInfo`（`apkContentsSigners`）取目前安裝憑證 digest；新下載 APK 以 `getPackageArchiveInfo`／`apksig` 取得憑證 digest 後比對。不一致即拒絕安裝，不可嘗試繞過 |
| 下載後 | （若金鑰輪替）憑證輪替 lineage 合法且新憑證在允許清單 | 只用 APK Signature Scheme v3 的 proof-of-rotation 驗證，不遠端自動信任新憑證；P0 單一憑證不啟用輪替 |
| **按「安裝」前** | 使用者明確按下安裝；`canRequestPackageInstalls()` 為 true | 未授權時以 `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` 導向系統設定，返回後重新檢查；使用者不授予就停止，不重複騷擾 |
| 啟動安裝器 | 以 FileProvider content URI + `FLAG_GRANT_READ_URI_PERMISSION` 交給系統安裝器 | 使用 `ACTION_VIEW` + MIME `application/vnd.android.package-archive`；最後仍由系統安裝器與使用者確認。App 不直接寫入其他 App 目錄，也不使用靜默安裝 API |

**重要區分：**

- **下載前**能驗的是「版本／通道／manifest 宣稱的 pin 與 checksum／資產大小」；**下載後、安裝器啟動前**才能對實際 APK bytes 驗 SHA-256、簽章、套件名稱與版本碼。任何文件或 UI 都不應把「下載前檢查 manifest 的簽章欄位」說成「已驗證 APK 簽章」。
- 若 `apksig` 這類 Java 驗簽程式庫未列入 P0 依賴，至少要用 `PackageManager.getPackageArchiveInfo`／`GET_SIGNING_CERTIFICATES` 取得簽章資訊，並依靠系統安裝器做最終簽章驗證；但**P0 設計要求在下載後、啟動安裝器前就拒絕憑證不符的檔案**，因此建議加入 `apksig` 或等價的完整驗簽流程，不能只驗 SHA-256。
- 安裝前也要確認目前安裝的 App 與下載 APK 的簽章憑證相同；Android 不允許不同簽章金鑰覆蓋安裝。這正是 debug APK 不能直接升級成 release APK 的原因（見第 4 節）。

### 3.5 下載與啟動系統安裝器

**下載階段：**

- 只有使用者明確按「下載」才發出 APK 的 HTTPS GET；`.apk.part` 寫入 `cacheDir/updates/`，顯示進度與取消按鈕；取消／逾時／HTTP 錯誤／TLS 錯誤／大小不符皆刪除 `.part` 並回到可重試狀態。
- 不使用明文 HTTP、不忽略 TLS 錯誤、不任意接受使用者貼上的下載網址；只從設定的 GitHub repo 的 releases 資產下載，追蹤重新導向時仍要求 HTTPS 且限制次數。
- 下載完成前不顯示「已下載」或「可安裝」；驗證通過後才將 `.part` rename 成 `.apk` 並顯示「安裝更新」按鈕。下載成功但驗證失敗，檔案立即刪除，不可留在可安裝位置。

**`REQUEST_INSTALL_PACKAGES` 與系統設定：**

```xml
<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
```

- 這是 **special app access**，不是一般執行期 permission dialog；App 無法自行授予。使用前檢查：

```kotlin
if (!packageManager.canRequestPackageInstalls()) {
    startActivity(
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:$packageName")
        )
    )
    // 回到前景後重新檢查；未開啟就停在說明畫面，不啟動安裝器
}
```

- 即使權限已開啟，仍必須等使用者按「安裝更新」才啟動系統安裝器；不可在下載完成後自動接續、不可在背景用 `startActivity` 偷開。部分 OEM（包含 Samsung）可能額外顯示「Install unknown apps」、Play Protect 或生物辨識確認；App 只能說明原因，不能繞過或反覆彈出。

**啟動安裝器：**

```kotlin
val apkUri = FileProvider.getUriForFile(
    context,
    "${context.packageName}.fileprovider",
    verifiedApkFile // 位於 cacheDir/updates/，已通過大小、SHA-256、簽章與版本檢查
)
val installIntent = Intent(Intent.ACTION_VIEW).apply {
    setDataAndType(apkUri, "application/vnd.android.package-archive")
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    clipData = ClipData.newRawUri("update-apk", apkUri)
}
startActivity(installIntent) // 從前景 Activity 呼叫；捕捉 ActivityNotFoundException 顯示錯誤
```

- 不要在 `file_paths.xml` 開放整個 `cacheDir` 或 `filesDir`；只開放 `updates/`（以及分享用的 `exports/`）。
- 安裝完成後舊行程可能被終止；下次啟動時重新讀取 `PackageManager` 版本，不依賴前景回傳結果。若使用者取消安裝，保留目前版本，已驗證 APK 可保留待重試或於下次啟動清除；`cacheDir` 不足時優先清理舊更新檔。
- `versionCode` 未遞增、`applicationId` 不同、`versionName` 不一致、簽章不同、`debuggable=true`（穩定通道）都要在下載後直接拒絕，而不是交給系統安裝器才顯示模糊錯誤。

### 3.6 失敗與威脅情境

| 情境 | 預期行為 |
|---|---|
| 網路中斷、TLS 失敗、GitHub API 限流 | 顯示可用錯誤訊息與重試；不阻擋錄音功能；不下載半套檔案 |
| 中間人替換 APK | TLS 保護加上下載後 SHA-256 不符即刪檔；簽章憑證 pin 為最終防線 |
| GitHub release／manifest 被竄改 | 攻擊者無法用不同金鑰產生通過 pin 的 APK；App 拒絕下載後不符憑證的 APK。絕不可因 manifest 寫了不同 `signerCertSha256` 就跟著信任 |
| 降級攻擊（提供較舊版本） | SemVer 必須大於目前版本，`versionCode` 也必須大於已安裝版本；否則拒絕 |
| 更新檔是 debug 或不同 applicationId | `getPackageArchiveInfo` 檢查 `debuggable`／套件名／版本，不符即拒絕 |
| 使用者未授予「安裝未知來源」 | 停在說明並開啟系統設定；返回未授予就不啟動安裝器 |
| 磁碟空間不足 | 下載前檢查 APK 大小＋保留空間；下載中 ENOSPC 即刪 `.part` 並回報失敗；不顯示可安裝 |
| 使用者在系統安裝器取消 | 目前版本不變；不重複自動啟動安裝器 |
| 更新後 App 行為改變 | UI 顯示版本與重點說明；必要時提供「跳過此版本」（本機設定）與手動再檢查；不自動下載 |

### 3.7 授權狀態（待使用者確認）

- 專案目前**沒有 `LICENSE` 檔案**；本報告不新增 `LICENSE`，也不套用其他專案的授權（無論 MIT、Apache-2.0、GPL 或其他）。
- 在公開 GitHub repo 或散佈 APK 前，必須由使用者明確決定授權條款；未授權的公開 repo 依著作權法預設保留所有權利，不等於可以自由使用、修改或再散布。
- 第三方依賴（Kotlin、AndroidX、Compose 等）各自帶有授權；未來加入依賴或原生函式庫時要保留其授權與 NOTICE，並在 release 前產生 Third-Party Notices。不要複製其他專案的程式碼或授權檔案進來。
- **授權確認是公開發布的前置條件（release blocker）**。本次只設計更新機制，不建立遠端 repo、不推送、不上傳任何二進位檔。

### 3.8 未來 Release 檢查清單（草案）

- [ ] 使用者已在 `LICENSE` 選定並確認授權；repo 可見性符合預期。
- [ ] `applicationId = com.hmy0901.yuacallrecorder` 未變；`versionCode` 嚴格大於上一版。
- [ ] `versionName` 為嚴格 SemVer；GitHub tag 為 `v<versionName>`；`prerelease` 旗標與 SemVer 一致。
- [ ] 使用固定 release keystore 簽章，且 `debuggable=false`；APK 經 `apksigner verify` 通過。
- [ ] `update-manifest.json` 的版本、versionCode、APK 檔名、大小、SHA-256、signerCertSha256 與實際 APK 一致。
- [ ] App 內嵌的簽章憑證 pin 與 release 憑證一致；P0 debug build 的更新功能保持停用。
- [ ] 未提交任何 keystore、密碼、環境檔或簽章秘密；log／CI 輸出無秘密。
- [ ] 下載後驗證失敗、憑證不符、磁碟不足與使用者取消路徑都有測試案例。
- [ ] README／隱私說明清楚寫出：預設不上傳、不上傳錄音、更新檢查只在使用者主動操作時連網。

---

## 4. 簽章安全原則

### 4.1 Debug APK：只在本機建置驗證

- P0 可在本機以 debug variant 建置 APK，驗證工具鏈、manifest、資源與簽章流程。Android debug keystore 通常位於使用者家目錄的 `.android/debug.keystore`，是自動產生且**僅供本機除錯**；不要修改、覆寫或提交它。
- Debug 簽章憑證與密碼是公開／可預測的，**不能當作更新信任錨點**；release 更新器必須停用於 debug build（例如 `BuildConfig` 的 signer pin 在 debug 為空，更新入口不顯示或顯示「僅 release 版本支援更新」）。
- Debug APK 與 release APK 簽章不同：直接以 release APK 覆蓋 debug 安裝會失敗，需先解除安裝（會清除 App 私有錄音資料，需明確警告）。正式發布的 alpha 版本從第一個對外版本起就應使用固定的 release 金鑰簽章，不要讓測試者從 debug 版升級。
- 本機驗證指令概念（**本次未執行**；尚無 App module 與 APK）：

```bash
JAVA_HOME=/data/tools/jdk17 ANDROID_HOME=/data/tools/android-sdk \
  ./gradlew :app:assembleDebug

BT=/data/tools/android-sdk/build-tools/35.0.0   # 或 AGP 實際採用版本
"$BT/apksigner" verify --verbose --print-certs \
  app/build/outputs/apk/debug/app-debug.apk
"$BT/aapt2" dump badging app/build/outputs/apk/debug/app-debug.apk | head
```

- Debug 憑證 digest 只作為「本機這次建置是否一致」的檢查，不寫死在 release 更新流程中。

### 4.2 Release keystore 與密碼

- **不得進 Git**：`*.jks`、`*.keystore`、`*.p12`、`*.pem`、`signing.properties`、`keystore.properties` 等已被目前 `.gitignore` 忽略，但忽略規則不是唯一防線；不要把金鑰放在 repo 目錄內，也不要用 `git add -f` 強制加入。
- **不得出現在日誌／產物**：不要 `println`／`Log.d`／`--info` 輸出密碼、alias 密碼、keystore 內容或環境變數；CI 使用受保護的 secret 存放，且避免在可公開的 build log 中回顯。`BuildConfig`、字串資源、版本目錄與 crash log 都不可包含密碼。
- **專案隔離**：使用**本專案專屬**的 keystore／alias 與環境變數（例如 `YUACALL_RELEASE_STORE_FILE`、`YUACALL_RELEASE_STORE_PASSWORD`、`YUACALL_RELEASE_KEY_ALIAS`、`YUACALL_RELEASE_KEY_PASSWORD`）；不要修改 `~/.gradle/gradle.properties` 或任何全域設定，不要重用、覆寫或匯入其他專案的簽章設定與金鑰庫。`signingConfigs` 只讀取本專案自己的環境變數／專屬外部檔。
- **Fail closed**：release 建置若缺少必要簽章環境變數，應直接失敗或拒絕產出可發布 APK；不可默默地用 debug key 簽 release 名稱的產物。Gradle 設定只在需要 release 簽章時解析憑證，避免一般 debug 建置被迫接觸秘密。
- **金鑰保管**：使用強密碼；金鑰庫離線備份於加密媒介或密碼管理系統；限制可存取者。建議 RSA 4096 或 EC P-256、長期有效期限；實際演算法／期限依未來發布通路（GitHub Releases 或 Google Play）決定。若日後採 Play App Signing，必須區分 upload key 與 app signing key，App 內 pin 的應是最終 APK 簽章憑證，不能誤 pin upload key。
- **驗證**：發布前對最終 APK 執行 `apksigner verify --verbose --print-certs`，確認 v2/v3 簽章有效、憑證 SHA-256 與內嵌 pin 一致；保存憑證 digest 供更新 manifest 使用，但不要把密碼放入文件。

### 4.3 金鑰輪替與身分連續性

- 更新可安裝的核心條件是**同一個 `applicationId` + 較高 `versionCode` + 與已安裝 App 相容的簽章憑證**。簽章憑證變更而不具備 Android 的輪替證明（APK Signature Scheme v3 lineage），系統會拒絕覆蓋安裝。
- P0 僅使用單一 release 憑證，不接受遠端 manifest 臨時指定新憑證。若未來需要輪替，先以舊金鑰簽署含 rotation lineage 的過渡版本，App 更新器驗證 lineage 與 pin 清單後才接受新憑證；不要把「信任 manifest 給的新指紋」當成輪替機制。
- 丟失 release keystore 且沒有 Play App Signing 或其他輪替安排，將無法對已安裝使用者更新，只能更換 applicationId 或要求解除安裝重裝（失去資料）。因此備份與權限管理屬於發布前置作業。

### 4.4 明確禁止事項（P0 與後續開發）

- 不將 release keystore／密碼寫入 Git、Issue、文件、聊天、APK 設定或日誌。
- 不改寫其他專案的金鑰、`gradle.properties`、`~/.android` 或全域 Gradle 設定；不使用 `sudo` 取得或修改簽章材料。
- 不以 debug 金鑰簽署要公開散布的 release APK；不在更新流程信任遠端臨時提供的簽章指紋。
- 不嘗試 Root、ADB、無障礙服務、`INSTALL_PACKAGES`、隱藏 API 或任何靜默安裝／繞過使用者同意的機制。
- 不擅自新增 `LICENSE` 或套用其他專案授權，不複製其他專案程式碼。

---

## 5. 待確認事項（給使用者／後續 P0 分工）

1. **授權條款**：目前標記「待使用者確認」，需明確選定後才可公開發布。
2. **GitHub repo 位址與可見性**：目前沒有遠端 repo；請提供公開 `<OWNER>/<REPO>` 後再實作更新端點。本次未建立、未推送。
3. **minSdk**：預設建議 31；若需 Android 10/11（API 29/30）研究機，請確認，屆時再擴充舊版 foreground service 分支與測試矩陣。
4. **首個對外版本的簽章方式**：是否由本機產生專屬 release keystore（不進 Git、由使用者保管），或未來改用 Google Play App Signing；P0 本機驗證先用 debug build，更新器在 debug 停用。
5. **實機驗證**：目前無連接實機；LINE 通話時 `playback.wav` 是否可取得、Android 15/16 MediaProjection 同意流程與前景服務限制、Samsung 安裝未知來源 App 的實際提示，都需要日後在 S25 Ultra 上手動測試。工具鏈與文件不能替代實機結果。

---

## 附錄：建議的 P0 落地順序（供下一步參考，本次未實作）

1. 建立最小 Android 專案（僅 `app` module，版本依 1.2 節），先跑通 debug build＋`apksigner` 驗證。
2. 實作 `noBackupFilesDir/recordings/` 的 WAV writer、manifest schema、狀態機與磁碟空間／失敗路徑（可先用測試音訊來源，不急著接 MediaProjection）。
3. 接上 SAF 匯出、FileProvider 分享與二次確認刪除；確認不申請外部儲存權限。
4. 在 S25 Ultra 上手動測試麥克風與 `AudioPlaybackCapture` 對 LINE 的實際可行性，據實記錄 `playback` 狀態。
5. 最後才接更新檢查；先以本機假資料測試 SemVer、SHA-256、憑證 pin 與系統安裝器流程，待 repo 與 release 簽章流程就緒後再啟用釋出。
