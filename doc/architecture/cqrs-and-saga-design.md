# CQRS 與輕量級 TCC / Saga 設計文件

> **適用專案**：`s3-module`（功能型半成型微服務，六角形架構＋CQRS，無 Domain Layer）  
> **核心原則**：**適度架構（Right-Sized Architecture）**——在「確保一致性、效能與演進彈性」與「避免過早引入重型分散式基礎設施」之間取得最佳平衡。

---

## 1. 架構定位總覽

本專案同時導入 **CQRS** 與 **TCC / Saga** 兩種分散式架構模式，但刻意選擇**最貼合基礎設施半成型微服務定位的輕量級實作層級**：

| 架構模式 | 本專案採用的層級 | 解決的核心問題 | 刻意不引入的重型方案（保留演進彈性） |
| :--- | :--- | :--- | :--- |
| **CQRS** | **Application-Level CQRS**（應用層讀寫職責、模型與交易屬性分離，共用單一 RDBMS） | 避免讀寫邏輯與交易設定糾纏，隔離純查詢熱路徑與狀態變更邏輯 | 異質雙資料庫同步（Write DB + Read DB / ES）、Event Sourcing |
| **TCC / Saga** | **輕量編排式狀態機（Orchestration-based State Machine）**＋ 三段式短交易 ＋ 排程對帳補償 | 解決 **RDBMS ↔ S3 跨系統雙寫不一致（Dual-Write Problem）**，同時避免長交易拖垮 DB 連線池 | Seata / Temporal 分散式交易引擎、Kafka / RabbitMQ 編舞式跨服務 Saga |

---

## 2. Application-Level CQRS 設計與實作對照

### 2.1 讀寫分離架構圖

```mermaid
flowchart LR
    subgraph Inbound["Presentation Layer (Inbound Adapters)"]
        FC["FileStorageController (/api/v1/files)"]
        MC["MultipartUploadController (/api/v1/multipart-uploads)"]
    end

    subgraph CommandSide["Command 側 (狀態變更 / 寫入)"]
        C1["Upload / Delete / Clone / Presigned / Multipart UseCases"]
        C2["BindFileUseCase (兩段式暫存綁定)"]
        CS1["FileStorageCommandService (@Transactional)"]
        CS2["TwoPhaseFileUploadCommandService (三段式短交易)"]
    end

    subgraph QuerySide["Query 側 (純唯讀查詢)"]
        Q1["GetFileUseCase"]
        QS["FileStorageQueryService (@Transactional readOnly=true)"]
    end

    subgraph Outbound["Outbound Ports & Infrastructure"]
        S3P["BlobStorageManagerPort -> S3BlobStorageManagerAdapter"]
        DBP["FileMetadata / MultipartSession RepositoryPorts -> JPA Adapters"]
    end

    FC --> C1 & C2 & Q1
    MC --> C1
    C1 -.->|"implements"| CS1
    C2 -.->|"implements"| CS2
    Q1 -.->|"implements"| QS

    CS1 & CS2 --> S3P & DBP
    QS --> S3P & DBP
```

### 2.2 Command 側與 Query 側元件對照表

| 維度 | Command 側（寫入與狀態變更） | Query 側（純唯讀查詢） |
| :--- | :--- | :--- |
| **Inbound Ports（UseCase）** | `UploadFileUseCase`、`DeleteFileUseCase`、`CloneFileUseCase`、`GeneratePresignedUrlUseCase`、`ManageMultipartUploadUseCase`、`BindFileUseCase` | `GetFileUseCase` |
| **輸入載體命名規範** | `V + N + Command`（`application/command/`）：<br>`StoreFileCommand`、`CloneFileCommand`、`BindFileCommand`、`GeneratePresignedUploadCommand`、`InitiateMultipartUploadCommand`、`CompleteMultipartUploadCommand` | `V + N + Query`（`application/query/`）：<br>`GetFileQuery`、`ListFilesQuery`、`GetPresignedDownloadQuery`、`GetPresignedUploadPartQuery` |
| **輸出載體（純 DTO）** | `FileGottenResult`、`PresignedUrlGottenResult`、`MultipartUploadGottenResult` | `FileGottenResult`、`FileContentGottenResult`、`FileListSearchedResult` |
| **實作 Service** | `FileStorageCommandService`<br>`TwoPhaseFileUploadCommandService` | `FileStorageQueryService` |
| **交易邊界策略** | 寫入操作使用標準 `@Transactional`；兩段式跨桶搬遷以 `TransactionOperations` 切分為三段式短交易 | 全類別宣告 `@Transactional(readOnly = true)`，跳過 Hibernate Dirty Checking 降低查詢開銷 |

### 2.3 架構邊界與權衡說明

1. **為何不拆雙資料庫（Read/Write DB）或導入 Event Sourcing？**
   - 本服務是供下游業務微服務複用的檔案基礎設施模組，中繼資料表（`s3_object_metadata`、`s3_multipart_upload_session`）結構單純且以主鍵 `file_id` / `upload_id` 點查為主，單一 RDBMS 搭配適當索引即可支撐高吞吐；過早引入雙庫非同步投影反而徒增最終一致延遲與維運成本。
2. **兩個唯讀預簽名方法的歸屬權衡**：
   - `generatePresignedDownloadUrl(GetPresignedDownloadQuery)` 與 `generatePresignedUploadPartUrl(GetPresignedUploadPartQuery)` 皆採 `Query` 載體並標記 `@Transactional(readOnly = true)`，目前為保持與所屬 UseCase（`GeneratePresignedUrlUseCase`、`ManageMultipartUploadUseCase`）高內聚而置於 `FileStorageCommandService`。
   - 因呼叫端嚴格依賴 `port/in/` 介面，日後若讀寫流量差異顯著（例如下載簽名 QPS 遠高於上傳），可將此二方法零痛點獨立抽移至 `FileStorageQueryService` 或 `PresignedUrlQueryService`，Controller 完全無須修改。

---

## 3. 輕量級 TCC / Saga 狀態機設計與實作對照

### 3.1 核心問題：為何需要 TCC / Saga？

在兩段式檔案上傳中，業務表單送出時需要同時完成「**將檔案由 `s3-temp-bucket` 搬遷至 `s3-test-bucket`**」與「**更新 RDBMS 檔案紀錄狀態為 `ACTIVE`**」。由於 RDBMS 與 S3 屬於兩個獨立分散式系統，無法納入同一筆 ACID 本地交易：
- 若將 S3 `CopyObject` 包進 `@Transactional`，大檔案跨桶複製會長時間霸佔資料庫連線池（HikariCP）。
- 若搬遷成功後、更新 DB 前發生 Pod 崩潰或網路斷線，會產生「正式桶已有檔、但 DB 仍停在搬遷中」的資料分裂。

因此本專案在 `TwoPhaseFileUploadCommandService` 採用 **三段式短交易 ＋ 狀態機最終一致性（TCC / Saga）**。

### 3.2 三段式短交易與異常補償流程圖

```mermaid
flowchart TD
    Req["呼叫 POST /api/v1/files/{fileId}/bind"] --> Auth["1. 檢核租戶歸屬 (防 IDOR) 與冪等性 (已 ACTIVE 直接回傳)"]
    Auth --> PreCheck["2. 交易外前置檢核：正式桶存在性 & 暫存檔存在性"]
    PreCheck --> TX1["3. [TX1 短交易] 原子 CAS 鎖定：PENDING_UPLOAD/FAILED -> INITIALIZED (寫入 target_bucket)"]
    TX1 -->|"CAS 失敗 (併發重複送出)"| Reject["拋出 FileStorageException，不觸發 S3 複製"]
    TX1 -->|"CAS 成功並立即 Commit"| Migrate["4. [交易外 I/O] S3 跨桶 CopyObject (Temp -> Formal) + Best-Effort DeleteObject (Temp)"]

    Migrate -->|"Copy 失敗 (情境 B)"| TX2Fail["5A. [TX2 短交易] 標記 FAILED (保留暫存檔供重試)"]
    TX2Fail --> ErrOut["拋出 FileStorageException (502)"]

    Migrate -->|"Copy 成功 (Delete 失敗僅記 WARN)"| TX2Ok["5B. [TX2 短交易] 原子 CAS：切換正式 bucket、清空 target_bucket、status -> ACTIVE"]
    TX2Ok -->|"正常提交"| OkOut["回傳 200 OK (FileBoundResource)"]

    TX2Ok -.->|"情境 C：DB 斷線或 Pod 崩潰，卡死於 INITIALIZED"| Sched["6. SchedulingConfig 定時觸發 reconcileStaleInitializedFiles()"]
    Sched --> Recon{"核對 S3 雙桶實際狀態"}
    Recon -->|"正式桶已存在"| FixActive1["Best-Effort 刪暫存檔 -> CAS 修復為 ACTIVE"]
    Recon -->|"僅暫存桶存在"| FixRetry["冪等重試跨桶搬遷 -> CAS 修復為 ACTIVE (失敗轉 FAILED)"]
    Recon -->|"雙桶皆不存在"| FixFail["CAS 標記為 FAILED"]
```

### 3.3 TCC / Saga 各階段與程式碼精準對照

| TCC / Saga 階段 | 對應方法與程式碼元件 | 實作機制與一致性保證 |
| :--- | :--- | :--- |
| **狀態機規則護欄** | `FileLifecycleStatus`（`application/status/`） | 集中定義五態（`PENDING_UPLOAD`、`INITIALIZED`、`ACTIVE`、`FAILED`、`ABORTED`）與 `canTransitionTo(...)`，杜絕非法跳轉 |
| **Try（預留與搶鎖）** | `TwoPhaseFileUploadCommandService.bindFile`<br>→ `ObjectMetadataJpaRepository.tryTransitionStatus` | 以 `TransactionOperations` 開啟獨立短交易，執行資料庫層級原子 CAS（`WHERE file_id = ? AND status IN ('PENDING_UPLOAD', 'FAILED')`），並同步遞增 `@Version` 樂觀鎖與寫入 `target_bucket` |
| **Confirm（交易外搬遷＋入帳）** | `TwoPhaseFileUploadCommandService.migrateObjectToFormalBucket`<br>→ `BlobStorageManagerPort.cloneFile` / `deleteFile`<br>→ `ObjectMetadataJpaRepository.tryCompleteBinding` | 1. 若正式桶已存在該物件則跳過複製（冪等）。<br>2. `CopyObject` 成功即視同搬遷成功；`DeleteObject` 採 Best-Effort，失敗僅記 `WARN` 由 `s3-temp-bucket` Lifecycle Policy 兜底。<br>3. 獨立短交易 `TX2` 以 CAS 切換 `bucket` 為正式桶、清空 `target_bucket` 並推進為 `ACTIVE`。 |
| **Cancel（異常回滾保留現場）** | `TwoPhaseFileUploadCommandService.bindFile` catch 區塊<br>→ `tryTransitionStatus(..., "FAILED", ...)` | 跨桶複製失敗時，以獨立短交易將 DB 轉為 `FAILED`，**刻意保留暫存檔**，讓呼叫端可於暫存檔過期前安全重試 |
| **Reconcile（逾時補償對帳）** | `SchedulingConfig.triggerStaleInitializedFileReconciliation`<br>→ `BindFileUseCase.reconcileStaleInitializedFiles`<br>→ `ObjectMetadataJpaRepository.findByStatusAndUpdatedAtBefore` | 受 `s3.reconciliation.enabled` 開關與 `idx_s3_object_status_updated` 索引支撐，定期掃描超過門檻（預設 5 分鐘）仍卡在 `INITIALIZED` 之紀錄，依 S3 雙桶實況冪等修復為 `ACTIVE` 或 `FAILED` |
| **GC（棄單資源回收）** | S3 原生 Lifecycle Policy（[bucket-setup-guide.md](../guide/bucket-setup-guide.md)） | 對 `s3-temp-bucket` 設定 24 小時 `Expiration` 與 `AbortIncompleteMultipartUpload`，免去自建掃桶排程 |

---

## 4. 未來升級為完整分散式業務微服務之演進路線

當本半成型微服務正式長出具體業務領域並需與其他微服務協作時，現有設計可依四階段無痛演進，**既有 `port/out/` 與 `infrastructure/` 幾乎無須重寫**：

| 演進階段 | 觸發條件 | 升級內容 |
| :--- | :--- | :--- |
| **階段 1（現況）** | 單一基礎設施半成型微服務 | Application-Level CQRS ＋ 輕量級程式內 TCC / Saga 狀態機 ＋ 排程對帳 |
| **階段 2（導入 DDD）** | 出現租戶配額、檔案審核、版本控管等複雜商業不變量 | 新增純 Java `domain/file/` Aggregate Root，將 `FileLifecycleStatus` 規則收斂為領域行為並產生 `FileBoundEvent` 等 Domain Event |
| **階段 3（跨微服務 Saga）** | 檔案綁定後需非同步通知下游微服務執行防毒掃描、OCR、縮圖或 AI 索引 | 於 `TX2` 同交易內寫入 **Transactional Outbox**，由 Debezium / Relay 發布至 Kafka / RabbitMQ，演進為事件驅動 Saga |
| **階段 4（獨立 Read Model）** | 檔案檢索條件變複雜（全文檢索、多維標籤聚合、超高 QPS 查詢） | 消費 Domain Event 非同步投影至 Read Replica 或 Elasticsearch，讓 `FileStorageQueryService` 改查專屬 Read Model |

---

## 5. 相關文件索引

- [Port-Adapter（六角形架構）設計文件](port-adapter-design.md)
- [兩段式檔案上傳模式架構分析](two-phase-file-upload-analysis.md)
- [持久化實體（Entity）與資料模型設計](entity-design.md)
- [預簽名直傳與下載架構設計](presigned-url-design.md)
- [兩段式檔案上傳測試情境（分冊五）](../testing/05-two-phase-upload-scenarios.md)
