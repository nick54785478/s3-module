# 兩段式檔案上傳模式（Two-Phase File Upload Pattern）架構分析與落地評估

> **分析來源**：[兩段式檔案上傳模式.docx](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/architecture/兩段式檔案上傳模式.docx)  
> **適用專案**：`s3-module`（基於 Spring Boot 4.2 + AWS SDK v2 的 S3 協議物件儲存半成型微服務）  
> **架構基準**：六角形架構（Hexagonal Architecture / Ports & Adapters）＋ CQRS（不引入 Domain Layer）  
> **落地狀態**：已實作於 `BindFileUseCase`、`TwoPhaseFileUploadCommandService`、`FileLifecycleStatus`、`SchedulingConfig` 與 `FileStorageController`（`/api/v1/files/staging/presigned-upload`、`/api/v1/files/{fileId}/bind`）

---

## 1. 核心問題背景：跨系統雙寫不一致（Dual-Write Problem）

在現代微服務系統中，檔案通常採「**實體存 Object Storage（S3 / MinIO / RustFS），中繼資料存 RDBMS（PostgreSQL / MySQL / H2）**」的分離架構。由於資料庫與物件儲存屬於兩個獨立的分散式系統，**無法納入同一筆 ACID 本地交易**，若缺乏狀態控管與隔離機制，會產生三大典型痛點：

1. **孤兒檔案（Orphan Files）**：使用者先上傳了檔案，但最終放棄提交表單或關閉瀏覽器，導致正式儲存桶堆滿沒有任何業務關聯的垃圾檔案。
2. **幽靈紀錄（Ghost / Dangling Records）**：DB 成功寫入檔案紀錄，但實體檔案上傳失敗或已被覆蓋，造成業務端後續讀取時回傳 `404 Not Found`。
3. **未驗證檔案污染與安全風險**：若開放前端直接將檔案寫入正式儲存桶（Formal Bucket），未經業務校驗、格式檢查或病毒掃描的檔案便會直接進入正式環境。

**兩段式檔案上傳模式（Two-Phase File Upload Pattern）**正是為了解決上述跨系統一致性與隔離問題而生的複合架構方案。

---

## 2. 三大底層設計模式拆解

本架構並非單一技巧，而是由三個經典雲端分散式設計模式組合而成：

| 設計模式 | 角色定位 | 解決的核心問題 |
| --- | --- | --- |
| **1. Valet Key Pattern（代客泊車鑰匙模式）** | 傳輸層效能解耦 | 後端核發限時、最小權限的 Pre-signed URL，由前端直傳檔案至 `Temp Bucket`，避免大檔案流量拖垮後端應用程式的頻寬、執行緒與記憶體。 |
| **2. Staging / Quarantine Bucket Pattern（暫存／隔離區模式）** | 實體資源與安全隔離 | 將儲存空間劃分為 `Temp Bucket`（暫存區）與 `Formal Bucket`（正式區）。前端僅具暫存區寫入權限；唯有通過表單提交與後端檢核的檔案才會被晉升（Promote）至正式區，同時為病毒掃描、影像壓縮或格式驗證保留天然的安全隔離閘道。 |
| **3. TCC / Saga 狀態機最終一致性（Try-Confirm-Cancel）** | 跨系統資料一致性 | 放棄不可行的強一致分散式交易，改透過 DB 狀態機（`INITIALIZED` → `COMPLETED` / `FAILED`）搭配冪等搬遷、背景垃圾回收（GC）與卡死狀態補償對帳，保證系統達成最終一致性。 |

---

## 3. 完整流程與狀態機設計

### 3.1 四階段循序流程圖（涵蓋正常與異常路徑）

```mermaid
sequenceDiagram
    autonumber
    actor User as 前端 (Client)
    participant API as 後端應用服務 (Application Service)
    participant DB as 資料庫 (RDBMS)
    participant Temp as Temp Bucket (暫存區)
    participant Formal as Formal Bucket (正式區)
    participant Batch as 背景 GC / 補償排程

    Note over User, Temp: 階段一：前端預上傳 (Valet Key + Staging)
    User->>API: 1. 請求暫存上傳 Pre-signed URL
    API-->>User: 回傳限時寫入 URL (僅限 Temp Bucket)
    User->>Temp: 2. 直傳檔案 (如 file_123_temp.jpg)
    Temp-->>User: 200 OK (含 ETag)

    alt 異常情境 A：使用者放棄提交表單
        Note right of Temp: DB 無紀錄，檔案滯留於 Temp Bucket
        Batch->>Temp: 超過保留時限 (如 24h)，由 Lifecycle Policy 自動刪除
    else 正常情境：使用者送出業務表單
        Note over User, Formal: 階段二：後端初始化與跨桶搬遷 (TCC Try -> Confirm)
        User->>API: 3. 提交業務表單 (附帶暫存 File Key / File ID)
        API->>Temp: 驗證暫存檔案是否存在 (HeadObject)
        API->>DB: [TX1] 寫入中繼資料 (Status = INITIALIZED)
        DB-->>API: TX1 Commit

        API->>Formal: 4. 跨桶複製 CopyObject (Temp -> Formal，移除 _temp)
        alt 異常情境 B：搬遷失敗 (逾時 / 權限不足 / 來源遺失)
            Formal-->>API: Copy Error
            API->>DB: [TX2] 更新狀態為 FAILED (保留暫存檔供排查或重試)
            API-->>User: 回傳錯誤，提示重試或重新上傳
        else 複製成功
            Formal-->>API: Copy OK
            API->>Temp: 5. 刪除暫存檔 DeleteObject (失敗則記 Warn 由 GC 兜底)
            API->>DB: [TX2] 更新狀態為 COMPLETED (Formal Bucket & Key)
            alt 異常情境 C：搬遷成功但 DB 更新失敗 / Pod 崩潰
                Note over DB, Formal: DB 停留在 INITIALIZED，但 Formal Bucket 已有檔案
                Batch->>DB: 掃描超過閾值仍停在 INITIALIZED 的紀錄
                Batch->>Formal: 檢查目標檔是否已存在 (HeadObject)
                Batch->>DB: 若已存在則冪等補償更新為 COMPLETED (否則重試或標記 FAILED)
            else DB 更新成功
                DB-->>API: TX2 Commit
                API-->>User: 6. 回傳業務處理成功
            end
        end
    end
```

### 3.2 檔案生命週期狀態機

```mermaid
stateDiagram-v2
    [*] --> TempUploaded : 前端透過 Pre-signed URL 直傳至 Temp Bucket

    TempUploaded --> PurgedByGC : 情境 A：使用者棄單，逾時由 Lifecycle Policy 刪除
    TempUploaded --> INITIALIZED : 使用者提交表單，後端寫入初始紀錄 (TX1)

    INITIALIZED --> COMPLETED : Copy 至 Formal 成功、刪除 Temp、更新 DB (TX2)
    INITIALIZED --> FAILED : 情境 B：搬遷失敗 (逾時/權限/檔案遺失)
    INITIALIZED --> Reconciling : 情境 C：搬遷後 DB 更新失敗，卡死逾時觸發補償排程

    Reconciling --> COMPLETED : 對帳確認 Formal 已有檔案 (或重試搬遷成功)
    Reconciling --> FAILED : 對帳確認 Temp 與 Formal 均無檔案或重試耗盡

    FAILED --> INITIALIZED : 使用者/系統在暫存檔過期前觸發重試
    FAILED --> PurgedByGC : 暫存檔逾時由 Lifecycle Policy 清理

    COMPLETED --> [*]
    PurgedByGC --> [*]
```

### 3.3 狀態與實體檔案位置對照矩陣

| 流程階段 | 資料庫紀錄與狀態 | Temp Bucket 檔案 | Formal Bucket 檔案 | 業務系統可見性 |
| --- | --- | --- | --- | --- |
| **前端已上傳、未送表單** | 無紀錄 | 存在（`*_temp`） | 不存在 | 不可見 |
| **表單送出、搬遷進行中** | `INITIALIZED` | 存在（`*_temp`） | 搬遷中（未確定） | 不可見（查詢層過濾） |
| **搬遷完成（Happy Path）** | `COMPLETED` | 已刪除（或待 GC 清理） | 存在（正式 Key） | **可見（唯一正式狀態）** |
| **搬遷失敗（情境 B）** | `FAILED` | 保留（供排查／重試） | 不存在 | 不可見 |
| **搬遷成功但 DB 失敗（情境 C）** | `INITIALIZED`（逾時） | 可能已刪除或仍殘留 | 存在（正式 Key） | 不可見（待補償排程修復為 `COMPLETED`） |
| **GC 回收完成（階段四）** | 無紀錄 或 `FAILED` | 已清除 | 不存在 | 不可見 |

---

## 4. 架構優勢評估

1. **極致的正式區潔淨度（Zero Orphan Pollution）**  
   使用者反覆選擇檔案、預覽後又取消表單，完全不會寫入資料庫，也不會在 `Formal Bucket` 產生任何殘留物件；所有廢棄成本被收斂在 `Temp Bucket` 的自動生命週期規則中。
2. **最小權限原則（Principle of Least Privilege）**  
   前端取得的 Pre-signed URL 僅被限定在 `Temp Bucket` 的寫入操作，完全無法覆蓋、刪除或枚舉 `Formal Bucket` 內的正式業務檔案。
3. **天然的安全與品質檢查閘道**  
   在檔案從 `Temp Bucket` 搬遷至 `Formal Bucket` 之前，系統可無縫插入 Magic Bytes 副檔名檢核、檔案大小上限驗證、ClamAV 病毒掃描、圖片縮圖或個資遮罩等流程，不合格的檔案直接攔截於隔離區。
4. **清楚的故障隔離與可觀測性**  
   透過明確的狀態欄位（`INITIALIZED` / `COMPLETED` / `FAILED`），監控系統只需追蹤「長時間滯留於 `INITIALIZED`」與「`FAILED` 比率」即可即時掌握跨系統一致性健康度。

---

## 5. 實務盲點、潛在風險與強化建議

雖然原始文件已點出「改用雲端原生 Lifecycle Policy」與「防範搬遷成功但 DB 更新失敗」兩大實務關鍵，但在實際導入生產環境時，仍有以下 **7 個高風險細節**必須補強：

### 5.1 交易邊界風險：嚴禁在 DB `@Transactional` 內執行 S3 搬遷
- **風險**：若將 `INSERT INITIALIZED` → `S3 CopyObject` → `UPDATE COMPLETED` 包在單一 Spring `@Transactional` 方法中，外部 S3 網路 I/O（大檔搬遷可能耗時數百毫秒至數十秒）會長時間佔用資料庫連線池（HikariCP），高併發下將直接導致全系統連線耗盡。
- **強化建議**：強制拆分為**三段式短交易（Short Transactions）**：
  1. `TX1`：寫入 `INITIALIZED` 紀錄並立即 Commit。
  2. **非交易區段**：呼叫 S3 `CopyObject`（與 `DeleteObject`）。
  3. `TX2`：更新狀態為 `COMPLETED`（成功）或 `FAILED`（異常）。

### 5.2 S3 `CopyObject` 的 5 GB 單次上限限制
- **風險**：S3 協議明確規定單一 `CopyObject` API 呼叫僅支援最大 **5 GB** 的來源物件。若系統同時支援分段上傳（Multipart Upload，單檔最高可達 5 TB），當使用者上傳超過 5 GB 的檔案至 `Temp Bucket` 後提交表單，直接呼叫 `CopyObject` 將會拋出 `EntityTooLarge` 錯誤。
- **強化建議**：在基礎設施層搬遷方法實作分流策略：先以 `HeadObject` 確認物件大小，`<= 5 GB` 使用標準 `CopyObject`；`> 5 GB` 則自動切換為 `CreateMultipartUpload` + `UploadPartCopy` + `CompleteMultipartUpload` 進行分段複製。

### 5.3 非原子性「Copy + Delete」的失敗處理原則
- **風險**：S3 協議沒有原生的跨 Bucket `Move` 指令，搬遷永遠是 `CopyObject` 接續 `DeleteObject`。若 `CopyObject` 已成功，但緊接著的 `DeleteObject` 因暫時性網路抖動失敗，若將整筆流程判定為 `FAILED`，反而會讓 Formal Bucket 出現已複製的孤兒檔。
- **強化建議**：**將「複製成功」視為搬遷成功的唯一判準**。`DeleteObject` 應以 best-effort 方式執行，失敗僅記錄 `WARN` 日誌並繼續將 DB 推進為 `COMPLETED`，殘留的暫存檔直接由 `Temp Bucket` 的 24 小時 Lifecycle Policy 自動兜底清除。

### 5.4 安全漏洞：不可信任前端回傳的暫存路徑與 `_temp` 檔名規則
- **風險**：原始文件示意前端直接以上傳後的 `file_123_temp.jpg` 路徑送回後端。若未做歸屬校驗，惡意使用者可能猜測或篡改 `filePath`，造成 **IDOR（越權綁定其他租戶的暫存檔案）** 或覆蓋他人的暫存物件。
- **強化建議**：
  - 請求 Pre-signed URL 時即由後端產生不可預測的 UUID `fileId` 與結構化路徑（含 `tenantId` 與日期分層），並透過 `ObjectKeyHelper` 消毒檔名。
  - 表單提交時，前端僅回傳 `fileId`（而非實體 S3 Path），後端必須比對操作者的 `tenantId` / 擁有者身分後才允許啟動搬遷。
  - 隔離機制應優先依賴**獨立的 `Temp Bucket`（或專屬 Prefix）**，而非僅依賴 `_temp` 字尾字串替換，避免原始檔名本身包含 `_temp` 時造成誤判。

### 5.5 狀態命名不一致與併發競態條件（Race Condition）
- **風險**：
  1. 原始文件交錯出現 `INITIALIZED` / `INIT` 與 `COMPLETED` / `COMPLETE`，若未統一 Enum 易造成查詢條件漏判。
  2. 當補償排程正在修復一筆逾時的 `INITIALIZED` 紀錄，同時前端使用者按下重試按鈕，可能造成雙重搬遷或狀態互相覆蓋。
- **強化建議**：
  - 統一正式狀態列舉（例如：`TEMP_UPLOADED` / `INITIALIZED` / `COMPLETED` / `FAILED` / `ABORTED`）。
  - 在 DB Entity 加入 `@Version` 樂觀鎖，且所有狀態轉換均採條件式更新（CAS：`UPDATE ... SET status = 'COMPLETED' WHERE file_id = ? AND status = 'INITIALIZED'`）。

### 5.6 跨 Bucket 複製的效能延遲與雲端成本考量
- **風險**：
  - 若 `Temp Bucket` 與 `Formal Bucket` 跨 Region 部署，公有雲會收取額外跨區流量費，且搬遷延遲大幅飆升。
  - 即使同 Region，同步搬遷數百 MB 以上的大檔案仍會顯著拉長表單提交 API 的回應時間。
- **強化建議**：
  - **同區部署**：強制要求 `Temp Bucket` 與 `Formal Bucket` 位於同一個 S3 叢集／同一個 Region（MinIO / RustFS 同叢集內部複製延遲極低）。
  - **大檔非同步化**：若業務允許，表單提交寫入 `INITIALIZED`（或搭配 Transactional Outbox 發送事件）後即可先回傳成功／處理中，由背景 Worker 非同步完成搬遷與掃毒，再推進至 `COMPLETED`。

### 5.7 Lifecycle Policy 必須同時包含未完成分段上傳清理
- **風險**：只設定「物件建立 24 小時後過期刪除」只會清除已完成 PUT 的完整暫存檔，**無法清除分段上傳（Multipart Upload）中斷後殘留的 Parts 碎片**，長期仍會造成隱形容量洩漏。
- **強化建議**：在 `Temp Bucket` 的 Lifecycle Policy 中，**同時配置兩條規則**：
  1. `Expiration`：一般物件建立滿 24 小時自動刪除。
  2. `AbortIncompleteMultipartUpload`：未完成的分段上傳超過 1 天自動中止並釋放分片空間。

---

## 6. 與現行 `s3-module` 架構之對照與演進方案

### 6.1 現況模式 vs. 兩段式雙桶模式比較

目前 `s3-module` 採用的是**單一 Bucket ＋ `PENDING_UPLOAD` 狀態機 ＋ `/confirm` 確認端點**模式；以下將現行實作與本文件分析的兩段式模式進行結構化對照：

| 比較維度 | 現行 `s3-module`（單 Bucket 確認模式） | 兩段式檔案上傳模式（雙 Bucket 暫存搬遷） |
| --- | --- | --- |
| **Bucket 架構** | 單一指定 Bucket（或預設 `s3-test-bucket`） | 雙桶隔離：`Temp Bucket` → `Formal Bucket` |
| **DB 寫入時機** | 產生 Pre-signed URL 時即寫入 `PENDING_UPLOAD` | 可延遲至表單提交時才寫入 `INITIALIZED`（或預先寫入 `TEMP_UPLOADED` 追蹤歸屬） |
| **確認／晉升動作** | `POST /api/v1/files/{fileId}/confirm` 僅執行 `HeadObject` 驗證並將狀態改為 `ACTIVE` | 驗證存在 → `CopyObject(Temp -> Formal)` → `DeleteObject(Temp)` → 更新為 `COMPLETED` |
| **孤兒檔案隔離** | 棄單檔案與正式檔案共處同一 Bucket（靠 DB `status` 區分） | 實體層徹底隔離，正式 Bucket 零污染 |
| **搬遷 I/O 成本** | 零額外 Copy 開銷（效能最高、延遲最低） | 每次確認需多一次跨 Bucket `Copy + Delete` |
| **適用場景** | 內部系統、對大檔零拷貝延遲敏感、信任度高之服務 | 對外公開服務、需防毒／內容審查、高潔淨度合規需求之正式業務 |

> [!TIP]
> **選型建議**：由於 `s3-module` 的定位是「供未來多個業務微服務複用的功能型半成型基礎服務」，**最理想的設計是同時支援兩種能力**：保留既有的單桶直傳確認（輕量快速），並向上擴充「兩段式綁定搬遷（Bind / Promote）」UseCase，由導入的微服務依資安等級與業務場景自由選用。

### 6.2 `s3-module` 現有元件盤點（高度可複用！）

檢視目前程式碼後發現，`s3-module` 的基礎設施層與應用層**已具備超過 85% 的底層能力**，導入兩段式模式完全不需推翻現有架構：

| 所需能力 | `s3-module` 現有對應元件 | 就緒狀態 |
| --- | --- | --- |
| 核發 Pre-signed PUT URL | `BlobStorageManagerPort.getPresignedUploadUrl(...)` | 已實作 |
| 驗證暫存檔案是否存在 | `BlobStorageManagerPort.doesObjectExist(bucket, key)` | 已實作 |
| 跨 Bucket 複製檔案 | `BlobStorageManagerPort.cloneFile(srcBucket, srcKey, dstBucket, dstKey)` | 已實作（待補 >5 GB 分段複製保護） |
| 刪除暫存檔案 | `BlobStorageManagerPort.deleteFile(bucket, path, name)` | 已實作 |
| 安全 Key 推導與防穿越 | `ObjectKeyGeneratorPort` / `ObjectKeyHelper` | 已實作（已含 `tenantId` 與 `yyyy/MM/dd` 防 Date Drift） |
| 中繼資料持久化表 | `ObjectMetadataEntity`（`s3_object_metadata`） | 已實作（建議新增 `@Version` 樂觀鎖與明確狀態列舉） |
| 檔案綁定命令模型 | `FileBoundCommand(fileId, tenantId)`（已預留於 `application/command/`） | 已定義草稿，可直接對接新 UseCase |

### 6.3 若導入 `s3-module` 之建議演進步驟（嚴格遵循 Hexagonal + CQRS）

若未來決定將兩段式模式正式落地於 `s3-module`，建議遵循本工作區 `.agents/AGENTS.md` 規範，依以下四步驟演進：

```mermaid
flowchart LR
    S1["Step 1：設定檔定義 temp-bucket 與 formal-bucket (僅注入 Application Service)"] --> S2["Step 2：Entity 新增樂觀鎖 @Version 與標準化狀態列舉"]
    S2 --> S3["Step 3：新增 BindFileUseCase (三段式短交易：TX1 INIT -> Copy/Delete -> TX2 ACTIVE/FAILED)"]
    S3 --> S4["Step 4：建立逾時 INITIALIZED 對帳補償任務與 Temp Bucket Lifecycle 範本"]
```

1. **設定層（Configuration & Application Layer）**：
   - 延續「Bucket 名稱不進 Infrastructure」原則，在 `application-*.yml` 新增 `s3.temp-bucket` 與 `s3.formal-bucket`（或由呼叫端傳入），僅於 Application Service 層注入使用，維持 `S3BlobStorageManagerAdapter` 完全無業務 Bucket 耦合。
2. **持久化層（`ObjectMetadataEntity`）**：
   - 新增 `@Version private Long version;` 欄位防範重試與補償排程的併發覆蓋。
   - 統一狀態值：`PENDING_UPLOAD`（暫存待上傳）→ `INITIALIZED`（鎖定搬遷中）→ `ACTIVE`（已晉升至 Formal Bucket，對齊現有查詢邏輯） / `FAILED`（搬遷失敗） / `ABORTED`（已中止）。
   - 為 `(status, updated_at)` 加上複合索引，讓逾時 `INITIALIZED` 補償查詢維持高效能。
3. **應用層（UseCase & CommandService）**：
   - 新增 `BindFileUseCase`（Inbound Port），接收 `BindFileCommand`（可整合現有 `FileBoundCommand` 的 `fileId`、`tenantId` 與目標 `formalBucket`）。
   - 在 `FileStorageCommandService` 內以 `TransactionTemplate` 明確切分 `TX1`（更新為 `INITIALIZED`）→ 交易外執行 `cloneFile` + `deleteFile`（且 `deleteFile` 失敗僅記 Warn）→ `TX2`（更新 `bucket` 為正式桶、狀態為 `ACTIVE`，異常則標記 `FAILED`）。
4. **維運與補償機制（GC & Reconciliation）**：
   - 於 [bucket-setup-guide.md](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/guide/bucket-setup-guide.md) 補充 MinIO / RustFS 設定 `Temp Bucket` Lifecycle Policy（24h Expiration + 1d AbortIncompleteMultipartUpload）的指令。
   - 新增冪等對帳補償排程（Scheduled Job），定期掃描 `status = INITIALIZED` 且 `updated_at < now - 5m` 的異常紀錄，依 `Formal Bucket` 存在性自動修復狀態。

---

## 7. 相關文件索引

- [原始參考文件：兩段式檔案上傳模式.docx](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/architecture/兩段式檔案上傳模式.docx)
- [Port 與 Adapter 架構設計](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/architecture/port-adapter-design.md)
- [JPA Entity 設計說明](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/architecture/entity-design.md)
- [大檔案分段上傳設計](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/architecture/multipart-upload-design.md)
- [Bucket 手動建立指南（MinIO / RustFS）](file:///d:/桌面/ModuleWorkSpace/s3-module/doc/guide/bucket-setup-guide.md)
