# P0 研究：通知存取、隱私同意與 UX

> 範圍：Android `NotificationListenerService`（NLS）作為 LINE 通話的可選提示訊號，以及錄音流程的同意與透明度。本文不是法律意見；正式上線前仍須按服務地區確認法規與平台政策。
> 官方文件查閱日期：2026-12-30。

## 結論摘要

- **可行**：使用者手動授予「通知存取權」後，NLS 可收到通知新增、更新、移除事件，並檢查 `StatusBarNotification` 的來源套件及通知物件。Android API 提供標題、文字、類別、Person 與 `CallStyle` 欄位；它們都是通知發布者提供的資料，不保證 LINE 一定填入或保持一致。
- **待實機驗證**：LINE Android 正式版在不同 Android/OEM、語言、通話類型、鎖屏預覽設定下實際發布什麼通知，以及通知更新/移除與接聽、掛斷的關係。`jp.naver.line.android` 是待裝置驗證的候選套件 ID，不可只憑顯示名稱認定。
- **不可行／不可承諾**：只靠 NLS 穩定取得 LINE 通話另一方的原始雙向音訊，或可靠判斷所有通知所代表的群組/單聊、來電/去電、已接聽/已掛斷。通知線索不足或互相矛盾時，**不自動錄音**，改由使用者手動選擇對象並按「開始錄音」。
- 首版建議 NLS 與自動錄音均預設關閉。錄音必須在清楚告知、可見的前景服務狀態下進行，通知提供「立即停止」；不得隱藏狀態或代替使用者操作系統授權畫面。

## 能力與限制

| API／欄位 | 可行的使用方式 | 限制與判定 |
|---|---|---|
| `NotificationListenerService`、`StatusBarNotification` | 使用者在系統設定授權後，接收通知發布、更新、移除回呼；先讀 `sbn.getPackageName()` 做來源白名單，再取該通知的必要欄位。 | **可行（授權後）**。這是高敏感的通知存取權，可能接觸其他 App 的通知；回呼到達不代表通話開始或結束。使用者可撤銷，服務也可能斷線。 |
| `Notification.EXTRA_TITLE`、`EXTRA_TEXT` | 在已通過套件篩選後，讀取非空文字作為短暫的候選訊號。 | **待實機驗證**。欄位可缺失、被遮罩、被本地化或因 LINE 版本改變；不得視為聯絡人身分或通話狀態的權威資料。 |
| `Notification.CATEGORY_CALL` | 作為通知發布者標記「通話／同步通訊請求」的提示。 | **可行但非證明**。類別是分類提示，不證明這一定是 LINE 通話、已接通或正在錄音；也可能未設定。 |
| `Notification.CallStyle` | API 31+ 的通話通知樣式；若發布者採用，可檢查 `EXTRA_CALL_TYPE`、`EXTRA_CALL_PERSON` 等欄位。CallStyle 類型包含 incoming、ongoing、screening、unknown。 | **可行但依發布者而定**。LINE 不一定採用此樣式；通知樣式或 `ongoing` 不能單獨證明使用者已接聽、已掛斷，也沒有普遍可靠的 outgoing 事件欄位。 |
| `Notification.EXTRA_PEOPLE_LIST`、`Person` | 通知若提供 Person 清單，可讀取其中非空的 `name`、`key` 或 `uri`；`Person` API 自 28 起可用。CallStyle 另有 caller Person 欄位。 | **待實機驗證**。所有欄位都可能為空、改變或不唯一；名字可能是群組名、別名或遮罩文字。除非在實機證明 `key`/`uri` 對 LINE 穩定且唯一，否則不得當成穩定聯絡人 ID。 |
| Android 15/16 敏感通知 | Android 15（API 35）文件描述：對偵測到 OTP 的通知，未受信任的 NLS 可能只取得已遮蔽內容；受信任的特定系統/裝置關聯情境可能有例外。 | **待實機驗證**實際遮罩結果及 OEM 行為。不得嘗試繞過遮罩，也不得把「取得 NLS 權限」宣稱為可讀所有敏感內容。Android 16（API 36）一般與 target SDK 行為變更文件未列出新的通用 NLS/OTP 讀取保證；不推論有額外讀取能力。 |
| `MediaProjection`／播放音訊擷取 | Android 5+ 提供媒體投影；Android 14+ 每個投影工作階段須有使用者同意，Token 受一次性使用規則約束。播放音訊擷取還要求 `RECORD_AUDIO`、系統投影同意、相同使用者設定檔，且來源 App 的音訊 usage/capture policy 允許。 | **可行但條件式；LINE 通話雙向原始音訊待實機驗證**。MediaProjection 不等於通話錄音 API，也不保證通話上行/下行音訊可擷取；禁止 UI 宣稱已驗證雙向原始音訊，除非針對支援清單逐機驗證。 |

### 隱私最小化實作界線

1. NLS 先比對精確套件 ID（例如候選 `jp.naver.line.android`，部署前需在正式 LINE 安裝上確認）；非 LINE 通知立即返回，不讀取其 extras、標題、文字或 Person，不呼叫全量通知列舉來檢查其他 App。
2. LINE 通知也只在可能與通話有關的事件中讀取必要欄位；不讀取、不保存、不記錄一般聊天通知內容。候選文字只在記憶體短暫比對，成功與否都清除，不寫入檔案、資料庫、分析事件或除錯日誌。
3. 儲存最少化的衍生狀態（例如「收到模糊通話候選」），不儲存原始通知、完整文字、Person 物件或其 URI。聯絡人別名屬使用者設定，留在本機；提供查看、刪除與停用方式。
4. NLS 權限未授予、遭撤銷、未連線、套件不符、欄位缺失或遮罩時，功能退回手動流程；不要用 AccessibilityService、畫面文字擷取或任何授權繞過替代 NLS。

## LINE 辨識風險與保守決策

LINE 通知文字會受語言、App 版本、通知預覽隱私設定、鎖屏遮罩、通知群組/合併及裝置廠商影響。即使某次取得姓名，也不能假設它跨版本穩定；也不能假設通知明確區分群組與一對一、來電與去電、響鈴與已接聽或掛斷。通知被移除可能是使用者清除或通知被替換，不等同掛斷。

### 聯絡人與規則

- 對象採使用者明確指定；每個對象有獨立啟用/停用、允許來電/去電規則及刪除控制。群組規則若無經驗證的穩定訊號，一律不支援自動匹配。
- `Person.key`/`uri` 僅在逐版本實測證實穩定且唯一後才可作為精確鍵。否則只接受使用者明確確認的完整別名；別名僅供手動候選，不自動認定身分。
- 不做子字串、模糊、相似度、音譯或「最接近姓名」自動比對；同名、多筆候選、未知方向、方向規則未開啟、群組/個人不明，一律拒絕自動啟動。
- 即使使用者為對象開啟自動規則，也必須同時具備已驗證套件、明確且經實機驗證的通話中訊號、唯一精確對象、方向符合規則、必要權限有效及使用者已同意自動模式。任一條件不成立時不自動錄音，提示手動選擇/開始。首版預設自動模式關閉。
- 不把通知移除視為掛斷。若無可靠結束訊號，維持清楚的錄音中通知並讓使用者手動停止；可設定安全逾時停止，但需先告知，且不能默默延長或在狀態不明時繼續錄音。

### UX 狀態機

```text
首次說明與同意
  ├─ 不同意 → 僅可使用不需錄音/通知存取的功能
  └─ 同意 → 權限逐項說明與請求
       ├─ 麥克風／通知權限或必要前置條件未具備 → 不開始錄音，顯示缺少項目
       ├─ NLS 未選擇或未授權 → 手動選擇對象、手動開始
       └─ NLS 已授權 → 僅觀察並篩選 LINE 通知
            ├─ 無候選／通知不完整／遮罩／身分或方向不明 → 不自動錄音；手動選擇/開始
            ├─ 候選符合設定但仍非已驗證訊號 → 顯示候選並等使用者確認
            └─ 所有自動規則及驗證條件均成立 → 才可依明確 opt-in 規則開始
錄音中（持續可見前景服務通知）→ 使用者停止／可靠失去必要資源／安全逾時 → 停止並完成本機檔案
```

辨識只是候選，不應直接改變音訊錄製狀態。通知 Listener 斷線或權限撤銷時，停止依賴通知的自動判斷；不因此隱藏錄音狀態。若錄音資源本身失效則停止擷取、呈現錯誤並完成或標示不完整檔案。

## 同意告知、權限引導與錄音中 UX

### 首次啟動：先解釋、再請求

建議使用者必須主動勾選並按「我已閱讀並同意」的繁體中文文案：

> **錄音前請先閱讀**
>
> 錄音可能受您所在地法律規範。開始前，請確認您有權錄音，並已取得通話各方適當同意。YuaCallRecorder 不會隱藏錄音狀態；錄音期間會顯示持續通知並提供立即停止。錄音檔預設只儲存在本機私有空間，不會自動上傳。
>
> 若啟用可選的 LINE 通知辨識，Android 會授予本 App 通知存取權；我們只在本機篩選指定 LINE 套件與通話候選，不讀取或保存其他 App 的聊天內容。通知可能不足以辨識對象或通話狀態，因此必要時需由您手動選擇與開始。
> **錄音效果限制：目前未驗證雙向原始音訊。**實際可錄內容可能受 Android、裝置、LINE 版本與音訊路由影響。

同意畫面需分開列出「法律與各方同意」「通知存取選擇」「本機儲存」等項目，允許使用者不同意 NLS 但使用手動工作流程；提供之後撤回通知存取、停止錄音與刪除檔案的方法。不要把同意聲明藏在條款中，也不要暗示 App 能代使用者取得對方同意。

### 權限引導順序

1. **麥克風**：說明錄音時用於擷取周遭/裝置可取得的音訊，再請求 `RECORD_AUDIO`。拒絕或撤銷即不錄音。Android 14+ 麥克風前景服務受使用中權限限制；應由可見 Activity 中的使用者操作開始，而非背景偷偷啟動。
2. **通知（本 App 發通知）**：Android 13+ 請求 `POST_NOTIFICATIONS`，明確說明前景服務通知用於顯示錄音狀態與「立即停止」。若使用者拒絕，Android 文件指出 FGS 通知不會出現在通知抽屜（仍可能在系統工作管理員顯示）；產品應因此禁止開始錄音，除非可維持等同明確、持續且可停止的可見狀態。
3. **MediaProjection（若該錄音模式真的使用）**：按下開始後才呼叫系統 `createScreenCaptureIntent()`，先提醒將出現 Android 系統單次工作階段同意視窗，逐次由使用者確認；不得模擬點擊、重用一次性 Token 或把拒絕當成同意。說明投影可能捕獲畫面/可允許的播放音訊，但不保證 LINE 通話雙向音訊。
4. **可選通知存取（NLS）**：在 App 內先說明它可看到通知資料，再由使用者自行進系統「通知存取權/裝置與 App 通知」頁面開啟本 App。這是特殊存取，不是 `POST_NOTIFICATIONS` runtime permission。Android 13+ 若安裝來源觸發受限制設定，使用者可能須先手動到「設定 → Apps → 本 App → 更多 → 允許受限制的設定」，再回通知存取頁開啟；各 OEM 標籤與路徑可能不同。只提供說明與前往系統設定，不自動啟用。此權限完全可選，不應阻止手動錄音。

### 錄音中前景服務通知

- 通知持續顯示，清楚標示狀態，例如：**「LINE 通話錄音中」**、**「模式：麥克風｜手動開始」**、計時與檔案儲存狀態。使用自有錄音通知頻道；不在鎖屏通知暴露對方姓名或通知原文。
- 提供可立即生效的 **「立即停止」**操作；停止後明確顯示「錄音已停止／檔案已儲存」或保存失敗原因，不得只清除通知而讓錄音繼續。
- 以簡短但醒目的狀態文字常態顯示：**「未驗證雙向原始音訊」**。不得使用「完整通話錄音」「雙方都已錄到」等未經驗證的文案；若只確認錄到單側/環境音，準確標示並允許使用者播放檢查。
- 前景服務依 Android 版本宣告相應 service type 與權限（例如 microphone；有投影時另依規範使用 mediaProjection），在服務存活期間提供可見通知。服務不得偽裝成無關通知、設法隱藏通知或移除停止控制。

## 官方來源

以下均為官方文件；「查閱」日期統一為 2026-12-30。文件中的 API level 為適用平台線索；OEM 設定畫面仍需實測。

| 官方文件 | 適用版本／用途 | URL |
|---|---|---|
| `NotificationListenerService` API reference | API 18+；NLS 宣告、系統回呼與連線生命週期 | https://developer.android.com/reference/android/service/notification/NotificationListenerService |
| `Notification` API reference | 通知 Extras、`CATEGORY_CALL`、Person/CallStyle 相關欄位 | https://developer.android.com/reference/android/app/Notification |
| `Notification.CallStyle` API reference | API 31+；incoming/ongoing/screening/unknown CallStyle 類型 | https://developer.android.com/reference/android/app/Notification.CallStyle |
| `Person` API reference | API 28+；`getName()`、`getKey()`、`getUri()` 等欄位 | https://developer.android.com/reference/android/app/Person |
| Android 15 行為變更（所有 App） | Android 15 / API 35；OTP 通知敏感資訊保護與 NLS 限制 | https://developer.android.com/about/versions/15/behavior-changes-all |
| Android 16 行為變更（所有 App） | Android 16 / API 36；核對平台普遍行為變更 | https://developer.android.com/about/versions/16/behavior-changes-all |
| Android 16 行為變更（target 16 App） | Android 16 / API 36；核對目標版本變更 | https://developer.android.com/about/versions/16/behavior-changes-16 |
| Google Android Help：受限制設定 | Android 13+ 適用步驟提示；OEM UI 可能不同 | https://support.google.com/android/answer/12623953?hl=en |
| `Settings` API reference | 系統設定入口/Intent；需由使用者完成授權 | https://developer.android.com/reference/android/provider/Settings |
| Notification runtime permission | Android 13 / API 33+；`POST_NOTIFICATIONS` 與 FGS 通知可見性 | https://developer.android.com/develop/ui/compose/notifications/notification-permission |
| Media projection | API 21+；Android 14 / API 34+ 單次同意與投影工作階段規則 | https://developer.android.com/media/grow/media-projection |
| Audio capture / AudioPlaybackCapture | API 29+；跨 App 播放音訊擷取前提與來源 App 限制 | https://developer.android.com/media/platform/av-capture |
| 宣告前景服務 | target API 34+ 的 FGS 型別與權限要求 | https://developer.android.com/develop/background-work/services/fgs/declare |
| Manifest permissions | `BIND_NOTIFICATION_LISTENER_SERVICE`、`RECORD_AUDIO` 等權限定義 | https://developer.android.com/reference/android/Manifest.permission |
