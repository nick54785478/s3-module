# 持久化實體（Entity）與資料模型設計文件

## 1. 設計定位與架構原則

本文件說明 `s3-module` 基礎設施層（`com.example.module.infrastructure.persistence`）之持久化實體、資料表結構、索引策略與雙表狀態聯動規範。

### 核心架構守則
1. **嚴格隔離於 Infrastructure Layer**：
   - 所有 JPA `@Entity` 實體僅存在於 `infrastructure/persistence/<module>/entity/`，**嚴禁洩漏至 `application/` 或 `presentation/`**。
   - 由 package-private 的 Outbound Repository Adapter（`ObjectMetadataRepositoryAdapter`、`MultipartUploadSessionRepositoryAdapter`）負責在 JPA Entity 與純 Java DTO（`FileGottenResult`、`MultipartUploadGottenResult`）之間進行防腐轉換。
2. **命名規範**：
   - 持久化實體一律以 **`N + Entity`** 命名（如 `ObjectMetadataEntity`、`MultipartUploadSessionEntity`），不使用 `JpaEntity` 等技術後綴。
   - 僅於基礎設施層實體使用 Lombok（`@Getter`、`@Setter`、`@Builder`、`@NoArgsConstructor`、`@AllArgsConstructor`），保留未來導入純 Java Domain Layer 的清晰邊界。
3. **採邏輯關聯而非資料庫實體外鍵（No FK Constraint）**：
   - 兩張表透過 `file_id` 建立邏輯關聯，不宣告 `@ManyToOne` 或實體外鍵約束，避免高併發上傳、非同步清理或未來分庫歸檔時的鎖表與刪檔阻塞。
4. **關閉 OSIV（`spring.jpa.open-in-view: false`）**：
   - 所有資料庫存取嚴格限定在 `Application Service` 的 `@Transactional` 邊界內完成，杜絕表現層觸發非預期延遲載入。

---

## 2. Entity 用途總覽與關聯圖（ER Diagram）

### 2.1 各 Entity 核心用途對照

| Entity | 資料表 | 定位與核心用途 | 主要讀寫服務／情境 |
| :--- | :--- | :--- | :--- |
| **`ObjectMetadataEntity`** | `s3_object_metadata` | **檔案主索引與生命週期紀錄**：將對外 `fileId` 對應至底層 S3 `(bucket, object_key)`，保存原始檔名、MIME 類型、檔案大小與狀態，並作為單檔上傳、預簽名直傳與分片上傳的統一檔案查詢來源。 | `FileStorageCommandService`（上傳、預簽名建立／確認、複製、刪除、分片完成／中止）、`FileStorageQueryService`（查中繼資料、串流下載） |
| **`MultipartUploadSessionEntity`** | `s3_multipart_upload_session` | **大檔案分段上傳工作階段追蹤**：以 S3 `upload_id` 為主鍵管控多步驟分段上傳流程，提供分片簽名熱路徑免 JOIN 查詢、狀態機防重覆操作護欄，以及逾時孤兒分片清理依據。 | `FileStorageCommandService`（`ManageMultipartUploadUseCase`：初始化、簽發分片 URL、合併完成、中止清理） |

### 2.2 實體關聯圖（ER Diagram）

```mermaid
erDiagram
    S3_OBJECT_METADATA {
        varchar(64) file_id PK "檔案唯一識別碼 (UUID)"
        varchar(128) tenant_id "所屬租戶識別碼"
        varchar(128) bucket "S3 Bucket 名稱"
        varchar(1024) object_key "S3 完整物件鍵值"
        varchar(512) original_file_name "原始檔名"
        varchar(256) content_type "MIME 類型 (Nullable)"
        bigint content_length "檔案位元組長度 (Nullable)"
        varchar(128) target_bucket "兩段式搬遷目標正式桶 (Nullable)"
        varchar(32) status "PENDING_UPLOAD / INITIALIZED / ACTIVE / FAILED / ABORTED"
        bigint version "JPA 樂觀鎖版本號"
        timestamp created_at "建立時間 (防 Date Drift 基準)"
        timestamp updated_at "最後更新時間"
    }

    S3_MULTIPART_UPLOAD_SESSION {
        varchar(256) upload_id PK "S3 分段上傳識別碼"
        varchar(64) file_id "關聯檔案識別碼 (邏輯關聯)"
        varchar(128) tenant_id "所屬租戶識別碼 (冗餘加速)"
        varchar(128) bucket "S3 Bucket 名稱 (冗餘加速)"
        varchar(1024) object_key "S3 完整物件鍵值 (冗餘加速)"
        varchar(512) original_file_name "原始檔名"
        varchar(256) content_type "MIME 類型 (Nullable)"
        varchar(32) status "INITIATED / COMPLETED / ABORTED"
        timestamp created_at "建立時間"
        timestamp updated_at "最後更新時間"
    }

    S3_OBJECT_METADATA ||--o{ S3_MULTIPART_UPLOAD_SESSION : "logically linked by file_id"
```

---

## 3. `ObjectMetadataEntity` 詳細設計

- **實體類別**：`com.example.module.infrastructure.persistence.object.entity.ObjectMetadataEntity`
- **Repository**：`com.example.module.infrastructure.persistence.object.repository.ObjectMetadataJpaRepository`
- **Adapter**：`com.example.module.infrastructure.adapter.persistence.ObjectMetadataRepositoryAdapter`（實作 `FileMetadataRepositoryPort`）
- **資料表名稱**：`s3_object_metadata`

### 3.1 核心用途與設計動機

1. **對外解耦底層 S3 儲存位置**：呼叫端與前端僅持有 UUID 格式的 `fileId`，無需知曉實體 `bucket` 與 `object_key`；日後搬遷 Bucket、切換 RustFS／MinIO／AWS S3 或調整鍵值目錄結構時，對外 API 合約完全不受影響。
2. **固化物件路徑防跨日 Date Drift**：建立當下即將 `ObjectKeyHelper` 依 `createdAt` 推導出的 `object_key` 寫入資料表，確保後續查詢、下載、複製與刪除皆精準定位同一份 S3 物件。
3. **還原原始檔名與預覽格式**：S3 `object_key` 已過濾空白與特殊字元；下載或簽發預覽連結時，透過本表保存的 `original_file_name` 與 `content_type` 產出正確的 RFC 5987 UTF-8 檔名標頭與預覽型別。
4. **統一納管三種上傳模式的生命週期**：無論是後端單檔直傳（直接 `ACTIVE`）、前端預簽名直傳（`PENDING_UPLOAD` → `ACTIVE`）或大檔案分片上傳（`PENDING_UPLOAD` → `ACTIVE` / `ABORTED`），最終皆收斂於本表供所有檔案查詢與下載 API 共用。
5. **多租戶隔離與對帳基礎**：透過 `tenant_id` 與 `(bucket, object_key)` 索引，支援依租戶統計容量配額，以及日後與 S3 實體儲存進行一致性對帳（Reconciliation）。

### 3.2 欄位定義

| 資料表欄位 | Java 屬性 | SQL / Java 型別 | 長度 | Nullable | 設計說明 |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `file_id` | `fileId` | `VARCHAR` / `String` | `64` | `NO`（PK） | 系統產生的 UUID 檔案唯一識別碼，對外隱藏真實 S3 實體路徑 |
| `tenant_id` | `tenantId` | `VARCHAR` / `String` | `128` | `NO` | 多租戶隔離識別碼（未指定時由應用層寫入 `default`） |
| `bucket` | `bucket` | `VARCHAR` / `String` | `128` | `NO` | 物件實際存放之 S3 Bucket 名稱（由呼叫端明確指定） |
| `object_key` | `objectKey` | `VARCHAR` / `String` | `1024` | `NO` | S3 完整鍵值（S3 協議單 Key 上限為 1024 bytes）；於建立時固化以防跨日 Date Drift |
| `original_file_name` | `originalFileName` | `VARCHAR` / `String` | `512` | `NO` | 保留未消毒前的原始檔名，供下載／預覽時產生 RFC 5987 UTF-8 `Content-Disposition` |
| `content_type` | `contentType` | `VARCHAR` / `String` | `256` | `YES` | 檔案 MIME 類型，供串流下載與預覽預簽名連結設定回應型別 |
| `content_length` | `contentLength` | `BIGINT` / `Long` | — | `YES` | 檔案位元組長度；預簽名與分段上傳初始階段（`PENDING_UPLOAD`）允許為 `NULL`，確認、綁定或合併時補寫 |
| `target_bucket` | `targetBucket` | `VARCHAR` / `String` | `128` | `YES` | 兩段式搬遷進入 `INITIALIZED` 時記錄目標正式區 Bucket，供逾時對帳補償使用；完成轉為 `ACTIVE` 時清空 |
| `status` | `status` | `VARCHAR` / `String` | `32` | `NO` | 物件生命週期狀態（對應 `FileLifecycleStatus`）：`PENDING_UPLOAD`、`INITIALIZED`、`ACTIVE`、`FAILED`、`ABORTED` |
| `version` | `version` | `BIGINT` / `Long` | — | `YES` | JPA `@Version` 樂觀鎖版本號，防範重試與補償排程併發覆寫狀態 |
| `created_at` | `createdAt` | `TIMESTAMP` / `LocalDateTime` | — | `NO` | 紀錄建立時間，與 `object_key` 內嵌日期分層保持一致 |
| `updated_at` | `updatedAt` | `TIMESTAMP` / `LocalDateTime` | — | `NO` | 最後狀態或大小異動時間 |

### 3.3 索引設計

| 索引名稱 | 欄位組合 | 設計用途 |
| :--- | :--- | :--- |
| `PRIMARY` | `file_id` | 單檔查詢、下載、預簽名、綁定、複製、刪除的主鍵 O(1) 定位 |
| `idx_s3_object_bucket_key` | `bucket, object_key` | 依 S3 實體位置反向查核、對帳（Reconciliation）或偵測孤兒物件 |
| `idx_s3_object_tenant` | `tenant_id` | 依租戶維度查詢檔案清單、統計容量或配額管理 |
| `idx_s3_object_status_updated` | `status, updated_at` | 加速兩段式搬遷逾時對帳任務掃描長期滯留 `INITIALIZED` 之異常紀錄 |

### 3.4 `status` 狀態字典（統一對應 `FileLifecycleStatus`）

| 狀態值 | 語意 | 寫入／轉換時機 |
| :--- | :--- | :--- |
| `PENDING_UPLOAD` | 已分配 `fileId` 與 `objectKey`，等待客戶端直傳至 S3 或暫存區 | `POST /api/v1/files/presigned-upload`、`POST /api/v1/files/staging/presigned-upload`、`POST /api/v1/multipart-uploads` |
| `INITIALIZED` | 兩段式綁定已鎖定並進入跨桶搬遷中（TCC Try 階段） | `POST /api/v1/files/{fileId}/bind`（TX1 原子 CAS 轉換） |
| `ACTIVE` | 實體物件已確認存在於正式區，可供查詢、下載與複製 | `POST /api/v1/files`、`POST /api/v1/files/default`、`POST /api/v1/files/{fileId}/confirm`、`POST /api/v1/files/{fileId}/bind`（TX2）、`POST /api/v1/files/{fileId}/clone`、`POST /api/v1/multipart-uploads/{uploadId}/complete`、逾時補償對帳修復 |
| `FAILED` | 兩段式跨桶搬遷失敗，保留暫存檔於 Temp Bucket 供排查或重試 | `POST /api/v1/files/{fileId}/bind` 搬遷失敗、逾時補償對帳確認遺失 |
| `ABORTED` | 對應分段上傳已中止，實體物件不存在 | `DELETE /api/v1/multipart-uploads/{uploadId}` |

---

## 4. `MultipartUploadSessionEntity` 詳細設計

- **實體類別**：`com.example.module.infrastructure.persistence.multipart.entity.MultipartUploadSessionEntity`
- **Repository**：`com.example.module.infrastructure.persistence.multipart.repository.MultipartUploadSessionJpaRepository`
- **Adapter**：`com.example.module.infrastructure.adapter.persistence.MultipartUploadSessionRepositoryAdapter`（實作 `MultipartUploadSessionRepositoryPort`）
- **資料表名稱**：`s3_multipart_upload_session`

### 4.1 核心用途與設計動機

1. **追蹤 S3 `upload_id` 多步驟交易生命週期**：大檔案分段上傳橫跨初始化、多片並行直傳與最終合併／中止；將工作階段獨立於檔案主表之外，可清楚記錄每次分段上傳的演進（同一業務重試亦可產生獨立工作階段而不污染主表結構）。
2. **高頻簽發分片連結免 JOIN 加速**：上傳數百 MB 至數 GB 大檔時，前端會連續呼叫 `GET /parts/{n}/presigned-url`；本表冗餘保存 `bucket` 與 `object_key`，讓每次簽名只需以主鍵 `upload_id` 單表 O(1) 查詢即可完成。
3. **狀態機防呆護欄**：作為 `FileStorageCommandService` 的前置檢查依據——僅允許 `INITIATED` 狀態的工作階段簽發分片、合併或中止，徹底阻擋對已 `COMPLETED`／`ABORTED` 工作階段的重複請求。
4. **孤兒分片逾時清理與維運稽核**：搭配 `idx_s3_multipart_status` 與 `created_at`，可快速找出長期滯留 `INITIATED`（例如使用者直接關閉瀏覽器）的未完成工作階段，供排程定期呼叫 S3 `AbortMultipartUpload` 釋放磁碟空間。

### 4.2 欄位定義

| 資料表欄位 | Java 屬性 | SQL / Java 型別 | 長度 | Nullable | 設計說明 |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `upload_id` | `uploadId` | `VARCHAR` / `String` | `256` | `NO`（PK） | 底層 S3 回傳的 Multipart Upload ID；因各 S3 實作（AWS／RustFS／MinIO）常回傳 Base64 長字串，長度預留至 `256` |
| `file_id` | `fileId` | `VARCHAR` / `String` | `64` | `NO` | 關聯至 `s3_object_metadata.file_id`，供合併或中止時同步更新檔案狀態 |
| `tenant_id` | `tenantId` | `VARCHAR` / `String` | `128` | `NO` | 冗餘儲存租戶資訊，方便工作階段稽核與按租戶統計 |
| `bucket` | `bucket` | `VARCHAR` / `String` | `128` | `NO` | 冗餘儲存目標 Bucket，使簽發各分片 URL（高頻熱路徑）無需 JOIN `s3_object_metadata` |
| `object_key` | `objectKey` | `VARCHAR` / `String` | `1024` | `NO` | 冗餘儲存固化後之 Object Key，確保跨日合併與中止時路徑完全一致 |
| `original_file_name` | `originalFileName` | `VARCHAR` / `String` | `512` | `NO` | 原始檔案名稱，供初始化回應與除錯追蹤 |
| `content_type` | `contentType` | `VARCHAR` / `String` | `256` | `YES` | 原始 MIME 類型 |
| `status` | `status` | `VARCHAR` / `String` | `32` | `NO` | 工作階段狀態：`INITIATED`、`COMPLETED`、`ABORTED` |
| `created_at` | `createdAt` | `TIMESTAMP` / `LocalDateTime` | — | `NO` | 初始化時間，供未來超時孤兒分片掃描判定 |
| `updated_at` | `updatedAt` | `TIMESTAMP` / `LocalDateTime` | — | `NO` | 狀態變更（完成或中止）時間 |

### 4.3 索引設計

| 索引名稱 | 欄位組合 | 設計用途 |
| :--- | :--- | :--- |
| `PRIMARY` | `upload_id` | 簽發分片 URL、合併與中止的高頻主鍵查詢 |
| `idx_s3_multipart_file_id` | `file_id` | 依檔案識別碼反查歷史分段上傳紀錄 |
| `idx_s3_multipart_status` | `status` | 定期排程掃描滯留 `INITIATED` 狀態的逾時孤兒工作階段 |

### 4.4 雙表狀態聯動對照

| 操作事件 | `s3_multipart_upload_session.status` | `s3_object_metadata.status` |
| :--- | :---: | :---: |
| 初始化分段上傳（`POST /multipart-uploads`） | `INITIATED` | `PENDING_UPLOAD` |
| 簽發分片預簽名（`GET .../parts/{n}/presigned-url`） | 須為 `INITIATED`（不變更） | `PENDING_UPLOAD`（不變更） |
| 合併完成（`POST .../{uploadId}/complete`） | `INITIATED` → **`COMPLETED`** | `PENDING_UPLOAD` → **`ACTIVE`**（同步更新 `content_length`） |
| 主動中止（`DELETE .../{uploadId}`） | `INITIATED` → **`ABORTED`** | `PENDING_UPLOAD` → **`ABORTED`** |

---

## 5. 參考 DDL 與跨資料庫遷移注意事項

目前開發與測試環境採用 H2 嵌入式資料庫並由 Hibernate 自動維護結構（`ddl-auto: update`／`create-drop`）；以下為標準參考 DDL：

```sql
CREATE TABLE s3_object_metadata (
    file_id            VARCHAR(64)   NOT NULL,
    tenant_id          VARCHAR(128)  NOT NULL,
    bucket             VARCHAR(128)  NOT NULL,
    object_key         VARCHAR(1024) NOT NULL,
    original_file_name VARCHAR(512)  NOT NULL,
    content_type       VARCHAR(256),
    content_length     BIGINT,
    target_bucket      VARCHAR(128),
    status             VARCHAR(32)   NOT NULL,
    version            BIGINT,
    created_at         TIMESTAMP     NOT NULL,
    updated_at         TIMESTAMP     NOT NULL,
    PRIMARY KEY (file_id)
);

CREATE INDEX idx_s3_object_bucket_key     ON s3_object_metadata (bucket, object_key);
CREATE INDEX idx_s3_object_tenant         ON s3_object_metadata (tenant_id);
CREATE INDEX idx_s3_object_status_updated ON s3_object_metadata (status, updated_at);

CREATE TABLE s3_multipart_upload_session (
    upload_id          VARCHAR(256)  NOT NULL,
    file_id            VARCHAR(64)   NOT NULL,
    tenant_id          VARCHAR(128)  NOT NULL,
    bucket             VARCHAR(128)  NOT NULL,
    object_key         VARCHAR(1024) NOT NULL,
    original_file_name VARCHAR(512)  NOT NULL,
    content_type       VARCHAR(256),
    status             VARCHAR(32)   NOT NULL,
    created_at         TIMESTAMP     NOT NULL,
    updated_at         TIMESTAMP     NOT NULL,
    PRIMARY KEY (upload_id)
);

CREATE INDEX idx_s3_multipart_file_id ON s3_multipart_upload_session (file_id);
CREATE INDEX idx_s3_multipart_status  ON s3_multipart_upload_session (status);
```

### 正式環境（PostgreSQL / MySQL）遷移注意事項
1. **MySQL InnoDB 索引鍵長度上限（3,072 bytes）**：
   - 在 MySQL `utf8mb4`（每字元最多 4 bytes）下，複合索引 `idx_s3_object_bucket_key (bucket(128), object_key(1024))` 總寬度達 `(128 + 1024) * 4 = 4,608 bytes`，會超過 InnoDB 預設上限 `3,072 bytes`。
   - **解法**：若正式庫採用 MySQL，建議改用前綴索引 `INDEX idx_s3_object_bucket_key (bucket, object_key(512))`，或新增 `object_key_hash VARCHAR(64)`（SHA-256）對 `(bucket, object_key_hash)` 建索引；若採用 **PostgreSQL** 則 B-Tree 索引支援上限更高（約 2,704 bytes 單項目壓縮），實務上一般短於 500 字元 Key 可直接運作，或同樣搭配雜湊欄位最穩妥。
2. **正式環境關閉自動 DDL**：
   - 上線時建議導入 **Flyway** 或 **Liquibase** 版控 SQL 遷移腳本，並將 `spring.jpa.hibernate.ddl-auto` 改為 `validate`。

---

## 6. 未來業務化擴充建議

當本半成型微服務正式演進為業務微服務並導入 Domain Layer 時，可依需求平滑擴充以下欄位：
- **併發控制**：於兩張表新增 `@Version private Long version;` 樂觀鎖欄位，防止短時間內重複送出 `/confirm` 或 `/complete` 產生競態條件。
- **完整性與去重**：新增 `etag VARCHAR(128)`、`checksum_sha256 VARCHAR(64)`，支援秒傳檢核與端對端完整性稽核。
- **業務綁定與生命週期**：新增 `business_type VARCHAR(64)`、`business_id VARCHAR(128)`、`tags_json TEXT`、`expired_at TIMESTAMP` 與軟刪除欄位 `deleted_at TIMESTAMP`，對應待接入的 `FileBoundCommand`／`FileDeletedCommand` 業務情境。
- **逾時清理索引強化**：將 `idx_s3_multipart_status` 升級為複合索引 `(status, created_at)`，使排程掃描 `WHERE status = 'INITIATED' AND created_at < ?` 走純索引範圍掃描。

---

## 7. 相關文件
- [Port-Adapter（六角形架構）設計文件](port-adapter-design.md)
- [S3 分片上傳機制與流程設計文件](multipart-upload-design.md)
- [API 測試情境總覽](../testing/00-api-test-scenarios.md)
