# YuaCallRecorder v0.1.0-alpha.2 — P0 研究員 C：通知狀態、指定對象、當次同意與簡化 UX

## 摘要

Alpha.1 的 LINE 候選提示是多重條件串接，任何一關不符都直接 `return`；部分錯誤還會被空的 `catch` 完全吞掉。現況沒有原因碼或事件計數，因此無法由程式回溯某次未提示的確切原因。最關鍵的設計界線是：通知只是一個可能的通話線索，不能證明通話已接通，更不能證明任何一方同意錄音。指定對象規則只能幫使用者篩出要提醒的候選，不能成為免除「本次通話取得各方同意」的白名單。

## Alpha.1 靜默丟棄路徑

依 `LineCallNotificationListener.onNotificationPosted` 的實際順序，候選通知必須逐項通過：

1. 套件名稱必須精確等於 `jp.naver.line.android`，否則 `acceptsPackage` 拒絕。
2. `notification_automation/candidate_prompt_enabled` 必須為 `true`；讀取預設值是 `false`。這是 listener 實際檢查的旗標，不是直接讀 `ConsentState.nlsOptInEnabled`。ConsentScreen 會在切換 NLS 選項時一併改變 candidate prompt 設定，但若設定未同步，listener 仍以此 preference 為準。
3. Android 13+ 必須有本 App 的 `POST_NOTIFICATIONS`，且 `NotificationManager.areNotificationsEnabled()` 為真。
4. 群組摘要通知直接排除；通知 extras 必須存在。初步分類允許 `CATEGORY_CALL` 或 CallStyle template 任一成立，但後面仍要求 CallStyle。
5. 必須是 CallStyle，且裝置 API 必須為 34+。因此 LINE 自訂樣式、只標 `CATEGORY_CALL` 的通知，以及 API 31–33 的 CallStyle 都會被拒絕。
6. `EXTRA_CALL_TYPE` 必須為 `CALL_TYPE_INCOMING`。去電、`CALL_TYPE_ONGOING`、screening 及未知值都不會提示。
7. 必須有 `EXTRA_CALL_PERSON`。若 `EXTRA_PEOPLE_LIST` 有多於一人，或其中任一人的 key/name 與 caller 不完全一致，也會拒絕。
8. Matcher 必須找到唯一、啟用中、方向允許且與穩定 person key 或未遮罩 alias 精確相符的規則；衝突別名、多條規則、遮罩/空白身份、沒有精確規則或方向未允許均不會顯示提示。Listener 只對 `EXACT_USER_CONFIRMED_ALIAS` 呼叫 `postPrompt`，matcher 回傳的其他候選（包括 ambiguous）一律不提示。

`try` 範圍內的通知資料、規則載入、權限或發提示錯誤都落入空 `catch`，未留下任何診斷。NLS 未授權或服務未連線則更早一步：listener 可能根本收不到 callback；目前四個檔案沒有呈現連線狀態。即使走到 `NotificationManager.notify`，使用者關閉候選通知頻道仍可能看不到提示；現碼沒有檢查該頻道是否被停用。App 通知權限、頻道偏好與 NLS 存取是不同狀態，不應合併成一個「已授權」燈號。

### 最可能的五類靜默原因（依程式阻斷影響排序，非實測頻率）

1. **NLS 未授權／未連線**：沒有 callback 就沒有任何提示；目前也沒有可見連線狀態或計數。
2. **候選提示未啟用**：listener preference 預設 `false`；即使 NLS 有權限也會立即丟棄。
3. **通知格式或平台不符**：自訂樣式、缺少 `EXTRA_CALL_PERSON`、多人 people list、或 API <34 都會被過濾；LINE 版本／裝置組合是否如此須以實機測試確認。
4. **來電型別不符／方向未知**：只有明確 `CALL_TYPE_INCOMING` 通過；ongoing 與 outgoing 不會被當作來電。
5. **身份或規則未精確命中**：遮罩姓名、同名衝突、規則未啟用或 incoming 未允許，都不會提示。另有通知權限／App 通知關閉／候選頻道封鎖等可見性阻斷，以及未被計數的例外。

以上是依控制流程列出的高影響失敗類別，不是 Alpha.1 遙測排行；目前沒有資料能證明實機上哪個原因最多。

## 零 PII 匿名原因碼診斷

建議改為「每個收到的通知只記一個終止原因」，僅保存本機累計計數（可提供重設），不存通知物件、時間戳、套件字串、姓名、person key、規則 ID、通知文字或逐事件紀錄。候選內容不得寫入 log。首頁顯示「最近測試／累計」摘要，明確標示計數只是通知處理結果，不是通話數或錄音數。

| 原因碼 | 終止條件與 UI 說明 |
|---|---|
| `IGNORED_NOT_LINE` | 來源套件不在允許清單；對使用者顯示「不是支援的 LINE 通知」。 |
| `PROMPT_DISABLED` | 候選提醒未啟用；「候選提醒目前關閉」。 |
| `NO_POST_NOTIF_PERM` / `APP_NOTIFICATIONS_DISABLED` | 分別代表執行期通知權限缺失、App 通知總開關關閉。 |
| `GROUP_SUMMARY` / `MISSING_EXTRAS` | 群組摘要，或沒有可檢查的通知 extras。 |
| `MISSING_CALL_CATEGORY` / `NOT_CALL_STYLE` | 既非通話類別也非 CallStyle；或只有通話類別但沒有 CallStyle。保持互斥：有 CallStyle 即不記為缺少類別。 |
| `UNSUPPORTED_API_LEVEL` / `NOT_INCOMING_CALL_TYPE` | API <34；或 CallStyle 型別不是明確 incoming（可在 UI 合併解釋為「平台未提供可確認的來電訊號」）。 |
| `MISSING_CALL_PERSON` / `AMBIGUOUS_PEOPLE` | 缺少 caller Person；或 people list 多人／身份不一致。 |
| `MASKED_OR_MISSING_IDENTITY` / `NO_EXACT_RULE` / `DIRECTION_DISABLED` / `AMBIGUOUS_RULE_MATCH` | 身份不可用、無精確規則、規則未允許此方向、或身份／規則衝突。 |
| `PROCESSING_ERROR` | 規則讀取或處理例外；只記總數，不保存錯誤內容或堆疊。 |
| `RULE_MATCHED_POSTED` | 規則命中且已呼叫 `notify`；只表示已送交通知管理器，不代表通知已顯示或被看見。 |

另以**即時狀態**（不混入通知原因計數）展示 NLS 授權／已連線／未連線、App 通知權限與候選頻道是否封鎖。`AMBIGUOUS_RULE_MATCH` 等 matcher 結果目前在 listener 中不是可見候選，需先改成明確終止原因才有計數。`RULE_MATCHED_POSTED` 也不能用來推斷提示成功送達。

## 來電、去電、接通與同意的判斷界線

Android 公開 CallStyle API 的語意包含 incoming、ongoing 與 screening；ongoing 代表進行中的 CallStyle，不提供可跨 App 信賴的來電／去電方向標準值。公開 API 沒有可供本 App 泛化判定 outgoing 的 CallStyle type。LINE 可以使用自訂通知或額外的私有格式，但不可將未文件化格式視為穩定契約；本版程式也只接受明確 incoming。

通知、CallStyle、caller 姓名、規則命中都只是候選線索。通知可能在接聽前出現；它無法證明對方已接通、目前仍在通話，或所有參與者同意錄音。規則中的 `allowIncoming`／`allowOutgoing` 是使用者對候選提醒方向的偏好，不是對方的同意紀錄。**同名、群組、方向不明、通話狀態不明或身份衝突，一律不得自動開始錄音，只能提示使用者手動確認；任何候選都不得背景靜默啟動。**

當次確認應讓操作者明確確認「已取得本次通話所有參與者適當同意」後才開始，並保持醒目的錄音中狀態與立即停止入口。App 可作為流程提醒，但不能代替各地法律判斷或替未出席的對方作同意；需依所在地規範及實際情況處理。

## 精簡 UX 與首頁資訊架構

- **一次性 App 設定精靈**：合併 App 自己重複出現的教學與確認；一步說明錄音限制及同意責任、一步選擇是否啟用 NLS 候選提醒、一步引導必要權限並顯示完成狀態。使用者仍可稍後從設定返回修正。
- **系統授權不跳過**：只在需要時啟動 Android 系統授權流程，清楚說明用途，不模擬或遮蔽系統視窗。NLS 使用者須在系統設定啟用；MediaProjection 系統音訊擷取是單次會話授權，不能以精靈或「記住我」繞過每次系統要求。
- **狀態分層、文案直白**：①「已授權待命／停止待命」只代表候選監聽設定，不代表錄音；②「候選提醒（尚未開始）」；③當次「已取得本次各方同意，確認並開始」；④「錄音中」持續顯示紅色／高對比狀態及固定「立即停止」；⑤權限被撤銷時顯示「需重新授權」與單一修復入口。不能把「指定對象」叫作「已同意」。
- **首頁首屏順序**：LINE 能力摘要（支援狀態、目前平台／格式限制）；待命與 NLS「有存取權／已連線」分開顯示；通知權限與候選頻道可見性；匿名原因碼摘要及「為什麼沒有提示？」；一鍵「簡短實機測試」；「匯入三星螢幕錄影音訊」入口。
- **簡短實機測試**：採使用者主動操作、非錄音的通知能力檢查；顯示 NLS 是否連線、App 通知／提示頻道是否開啟及上次終止原因。只有真實 LINE 通知才可驗證 LINE 格式是否命中，測試不得自行開始錄音，也不得宣稱已驗證通話接通或對方同意。

## 依據與限制

程式依據：`LineCallNotificationListener.kt`、`CallNotificationMatcher.kt`、`HomeScreen.kt`、`ConsentScreen.kt`。以下 Android 文件用來界定公開平台 API；不是 LINE 實作保證，也不是法律意見。

- [Android `Notification.CallStyle` API reference](https://developer.android.com/reference/android/app/Notification.CallStyle)
- [Create a call style notification](https://developer.android.com/develop/ui/compose/notifications/call-style)
- [Notification listener service API reference](https://developer.android.com/reference/android/service/notification/NotificationListenerService)
- [Notification runtime permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
- [Create and manage notification channels](https://developer.android.com/develop/ui/compose/notifications/channels)
