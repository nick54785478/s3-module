# S3 分片上傳（Multipart Upload）機制與流程設計文件

## 1. 概述與設計目標

當上傳檔案體積較大（實務上通常 **≥ 100 MB**）或處於不穩定網路環境時，傳統的單次 `HTTP PUT` 上傳會面臨以下瓶頸：
- **網路中斷成本高**：傳到 95% 斷線必須從頭重傳。
- **無法並行加速**：單一連線受限於單條 TCP 頻寬，吞吐率差。
- **單檔上限限制**：S3 協議單次 `PutObject` 最大僅支援 5 GB。
- **應用伺服器頻寬與記憶體壓力**：若檔案全部經由後端代理轉送，極易拖垮微服務吞吐量。

### 本專案採用架構：Control Plane 與 Data Plane 分離
`s3-module` 採用「**後端控管狀態與簽名（Control Plane）＋前端直傳分片至 S3（Data Plane）**」的混合模式：
- **Control Plane（`s3-module` + 資料庫）**：負責 Bucket 存在性檢核、Object Key 統一推導、工作階段生命週期狀態機、離線簽發各分片 SigV4 預簽名 URL，以及合併／中止調度。
- **Data Plane（客戶端 ↔ RustFS / MinIO / AWS S3）**：大檔案實際位元組流量由客戶端切分後**並行直傳**至 S3 儲存節點，完全不經過後端微服務。

---

## 2. S3 分片上傳核心機制與協議規範

### 2.1 四階段協議模型
S3 分片上傳本質上是一個具備工作階段識別碼（`UploadId`）的分散式交易流程：
1. **初始化（`CreateMultipartUpload`）**：向 S3 宣告即將開始分片上傳特定 `(Bucket, Key)` 與 `Content-Type`，取得全域唯一的 `UploadId`。
2. **分片上傳（`UploadPart`）**：客戶端將檔案切割為多個分片，以 `(UploadId, PartNumber)` 並行上傳；S3 每收到一片即回傳該分片的 `ETag`。**同一 `PartNumber` 重複上傳會安全覆寫**（天然支援單片重試）。
3. **合併完成（`CompleteMultipartUpload`）**：提交所有分片的 `(PartNumber, ETag)` 清單，由 S3 伺服器端將分片組裝為單一不可變物件，此時物件才對外可見。
4. **中止清理（`AbortMultipartUpload`）**：若中途取消或超時，通知 S3 立即釋放已暫存的分片磁碟空間。

### 2.2 硬性協議限制與跨廠商注意事項

| 項目 | 協議規定／實務限制 | 本專案處理方式 |
| :--- | :--- | :--- |
| **單分片大小** | 除最後一片外，每片**必須 ≥ 5 MB**（最大 5 GB）；最後一片可 < 5 MB（若總檔 < 5 MB 亦允許單片合併） | 建議前端依檔案大小採 5 MB ~ 50 MB 切分 |
| **分片序號（`partNumber`）** | 整數範圍 **`1 ~ 10,000`**（理論單檔最大約 5 TB） | `S3BlobStorageManagerAdapter` 強制檢核範圍 |
| **合併清單排序** | S3 要求 `CompleteMultipartUpload` 之 `PartNumber` 必須嚴格遞增 | `S3BlobStorageManagerAdapter` 自動依 `partNumber` 遞增排序並 trim ETag |
| **合併後 ETag 特性** | 格式為 `<MD5(各分片二進位MD5串接)>-<分片數>`，**不等於整檔 MD5** | 切勿以合併後 ETag 直接比對原檔 MD5 |
| **CORS `ExposeHeaders`** | 瀏覽器直傳若未暴露 `ETag`，JS 無法從 Response Header 讀取分片 ETag | 須於 Bucket CORS 設定 `"ExposeHeaders": ["ETag"]`（詳見 [bucket-setup-guide.md](../guide/bucket-setup-guide.md)） |
| **跨廠商 Checksum 相容** | AWS SDK v2.30+ 預設啟用 Flexible Checksums，可能與 RustFS / MinIO / R2 衝突 | 預設啟用 `s3.checksum-when-required=true`（`WHEN_REQUIRED`） |
| **內外網簽章一致性** | Docker / K8s 內網端點與瀏覽器存取端點不同會導致 SigV4 `Host` 簽章失敗 | 透過 `s3.public-endpoint` 讓 `S3Presigner` 獨立對外網主機簽章 |

---

## 3. 本專案分層元件與雙表資料模型

### 3.1 六角形架構元件職責

| 分層 | 類別 | 職責 |
| :--- | :--- | :--- |
| **Presentation** | `MultipartUploadController` | 對外暴露 `/api/v1/multipart-uploads` 四支 REST API 與 OpenAPI 規格 |
| **Presentation** | `FileStorageResourceAssembler` | Request Resource ↔ Application Command / Result ↔ Response Resource 防腐轉換 |
| **Application (Port In)** | `ManageMultipartUploadUseCase` | 定義初始化、簽發分片 URL、完成合併與中止四項業務合約 |
| **Application (Service)** | `FileStorageCommandService` | 協調狀態機檢核、交易控制、雙表更新與 Outbound Ports 呼叫 |
| **Application (Port Out)** | `BlobStorageManagerPort`、`ObjectKeyGeneratorPort`、`MultipartUploadSessionRepositoryPort`、`FileMetadataRepositoryPort` | 純 Java 抽象合約，隔離 S3 SDK 與 JPA 實體 |
| **Infrastructure (Adapter)** | `S3BlobStorageManagerAdapter`、`ObjectKeyGeneratorAdapter`、`MultipartUploadSessionRepositoryAdapter`、`ObjectMetadataRepositoryAdapter` | 封裝 AWS SDK v2（`S3Client` / `S3Presigner`）、路徑防穿越與 H2/JPA 存取 |

### 3.2 雙表聯動設計與防跨日 Date Drift

分片上傳期間同時維護兩張資料表，透過 `file_id` 關聯：

1. **`s3_multipart_upload_session`**（PK：`upload_id`）
   - 記錄 `upload_id`、`file_id`、`tenant_id`、`bucket`、`object_key`、`original_file_name`、`content_type`、`status`、`created_at`、`updated_at`。
   - 專門追蹤分片工作階段的狀態演進，並作為簽發分片連結、合併與中止前的狀態護欄。
2. **`s3_object_metadata`**（PK：`file_id`）
   - 與單檔上傳共用同一份檔案中繼資料表；初始化時即預先寫入 `PENDING_UPLOAD`，合併成功後轉為 `ACTIVE` 並補上最終 `content_length`，讓既有的查詢、下載、預簽名與刪除 API 無縫銜接。
3. **防跨日 Date Drift 機制**：
   - `ObjectKeyHelper` 以初始化當下的 `createdAt` 產生 `{tenantId}/{yyyy/MM/dd}/{fileId}_{safeFileName}` 並持久化至兩張表；即便上傳橫跨午夜（例如 23:58 初始化、00:05 合併），後續所有操作皆讀取資料庫固化的 `object_key`，絕對不會因日期跳號造成找不到分片或 404。

---

## 4. 雙表狀態機

```mermaid
stateDiagram-v2
    direction LR

    [*] --> INITIATED : POST /api/v1/multipart-uploads\n(S3 CreateMultipartUpload\n+ ObjectMetadata = PENDING_UPLOAD)

    INITIATED --> INITIATED : GET .../parts/{n}/presigned-url\n(簽發分片 PUT URL，可重複／重試)

    INITIATED --> COMPLETED : POST .../{uploadId}/complete\n(S3 CompleteMultipartUpload\n+ ObjectMetadata = ACTIVE)

    INITIATED --> ABORTED : DELETE .../{uploadId}\n(S3 AbortMultipartUpload\n+ ObjectMetadata = ABORTED)

    COMPLETED --> [*]
    ABORTED --> [*]
```

### 狀態保護規則
- 僅有處於 **`INITIATED`** 的工作階段允許執行：
  - 簽發分片預簽名 URL（`generatePresignedUploadPartUrl`）
  - 合併完成（`completeMultipartUpload`）
  - 主動中止（`abortMultipartUpload`）
- 若工作階段已為 **`COMPLETED`** 或 **`ABORTED`**，任何重複操作皆會立即被 `FileStorageCommandService.findInitiatedSessionOrThrow` 攔截，回傳 `502 STORAGE_ERROR`（並指明當前狀態），避免對已關閉的 S3 `UploadId` 送出無效請求或破壞中繼資料一致性。

---

## 5. 端對端分片上傳流程

### 5.1 完整時序圖

```mermaid
sequenceDiagram
    actor Client as 客戶端 (瀏覽器 / App / 微服務)
    participant API as MultipartUploadController
    participant Svc as FileStorageCommandService
    participant DB as H2 / RDBMS (Session + Metadata)
    participant S3Adp as S3BlobStorageManagerAdapter
    participant S3 as S3 儲存節點 (RustFS / MinIO / AWS)

    Note over Client,S3: 階段 1：初始化分片上傳 (Control Plane)
    Client->>API: POST /api/v1/multipart-uploads (bucket, originalFileName, contentType)
    API->>Svc: initiateMultipartUpload(command)
    Svc->>S3Adp: checkBucketExists(bucket)
    S3Adp->>S3: HEAD /{bucket}
    S3-->>S3Adp: 200 OK
    Svc->>S3Adp: initiateMultipartUpload(bucket, objectKey, contentType)
    S3Adp->>S3: POST /{bucket}/{key}?uploads (附推導後 Content-Type)
    S3-->>S3Adp: uploadId
    Svc->>DB: save ObjectMetadata (PENDING_UPLOAD) & MultipartSession (INITIATED)
    API-->>Client: 201 Created (uploadId, fileId, objectKey, status=INITIATED)

    Note over Client,S3: 階段 2：並行簽名與直傳分片 (Data Plane 不經後端)
    par 分片 1..N 並行處理 (單片 >= 5 MB)
        Client->>API: GET /api/v1/multipart-uploads/{uploadId}/parts/{N}/presigned-url
        API->>Svc: generatePresignedUploadPartUrl(query)
        Svc->>DB: findByUploadId(uploadId) [檢核 INITIATED]
        Svc->>S3Adp: getPresignedUploadPartUrl(bucket, key, uploadId, N, expiry)
        Note right of S3Adp: 本地離線計算 SigV4 簽章\n優先採用 s3.public-endpoint
        API-->>Client: 200 OK (partUrl)
        Client->>S3: HTTP PUT partUrl (分片 N 位元組)
        S3-->>Client: 200 OK (Header: ETag_N)
    end

    alt 階段 3A：所有分片成功 -> 合併完成
        Client->>API: POST /api/v1/multipart-uploads/{uploadId}/complete (partETags, contentLength)
        API->>Svc: completeMultipartUpload(command)
        Svc->>DB: findByUploadId(uploadId) [檢核 INITIATED]
        Svc->>S3Adp: completeMultipartUpload(bucket, key, uploadId, partETags)
        Note right of S3Adp: 自動依 partNumber 遞增排序\n並正規化 ETag 字串
        S3Adp->>S3: POST /{bucket}/{key}?uploadId={uploadId} (XML CompletedParts)
        S3-->>S3Adp: 200 OK (物件正式合併可見)
        Svc->>DB: ObjectMetadata -> ACTIVE (寫入 contentLength), Session -> COMPLETED
        API-->>Client: 200 OK (status=COMPLETED)
    else 階段 3B：使用者取消或無法恢復失敗 -> 主動中止
        Client->>API: DELETE /api/v1/multipart-uploads/{uploadId}
        API->>Svc: abortMultipartUpload(uploadId)
        Svc->>DB: findByUploadId(uploadId) [檢核 INITIATED]
        Svc->>S3Adp: abortMultipartUpload(bucket, key, uploadId)
        S3Adp->>S3: DELETE /{bucket}/{key}?uploadId={uploadId}
        S3-->>S3Adp: 204 No Content (暫存分片已釋放)
        Svc->>DB: ObjectMetadata -> ABORTED, Session -> ABORTED
        API-->>Client: 204 No Content
    end
```

### 5.2 各階段關鍵細節說明

1. **階段 1（初始化）**：
   - `bucket` 為必填參數，且系統**不會自動建立 Bucket**；若目標 Bucket 尚未手動建立，於 `checkBucketExists` 即提前失敗並回傳 `502 STORAGE_ERROR`。
   - `S3BlobStorageManagerAdapter` 會於 `CreateMultipartUploadRequest` 階段就帶入經過 `resolvePreviewContentType` 推導的 `Content-Type`（例如文字／Markdown 檔案附帶 `charset=utf-8`），確保合併完成後的物件具備正確的預覽型別。
2. **階段 2（分片直傳與重試）**：
   - `S3Presigner` 為純本地加密運算，無需對 S3 發起網路請求，因此即使前端一次申請數十個分片 URL 延遲也極低。
   - **單片重試**：若第 `k` 片傳輸途中逾時或回傳 5xx，客戶端只需重新申請（若 URL 過期）或重用原本未過期的 `partUrl` 重傳第 `k` 片即可，S3 會自動以新上傳的內容覆寫該 `partNumber`。
3. **階段 3A（合併）**：
   - 前端收集完所有分片回應 Header 的 `ETag` 後，以 `Map<Integer, String>` 送給 `/complete`；即使前端併發完成順序為 `3, 1, 2`，後端會自動排序為 `1, 2, 3` 再送出 S3 合併請求。
   - 合併完成後，呼叫方即可使用回傳的 `fileId` 直接呼叫 `/api/v1/files/{fileId}`、`/content` 或 `/presigned-url` 進行查詢、下載與預覽。
4. **階段 3B（中止）**：
   - 透過 `DELETE /api/v1/multipart-uploads/{uploadId}` 明確釋放 S3 暫存空間並將雙表狀態更新為 `ABORTED`。

### 5.3 分片預簽名網址（Part Pre-signed URL）的決定機制與結構拆解

每片上傳網址並非透過變更檔名區分（不會產生 `file.part1`、`file.part2`），而是依 S3 協議標準在**同一個物件路徑**後加上 `partNumber` 與 `uploadId` Query 參數並進行 SigV4 離線簽章：

```text
http://localhost:9000 / {bucket} / {objectKey} ? partNumber=1 & uploadId={uploadId} & X-Amz-Expires=1200 & X-Amz-Signature=...
└─────── 端點 ───────┘  └── Step 1 鎖定的路徑 ──┘  └──── 告訴 S3 這是哪一單的第幾塊 ────┘  └────────── 時效與防篡改簽章 ──────────┘
```

各段組成元素的決定權責如下：

| 網址組成 | 決定來源 | 程式碼位置與保護機制 |
| :--- | :--- | :--- |
| **`partNumber`**（分片序號） | **前端／呼叫端**依檔案總長自行切分後指定（`1 ~ 10000`） | `S3BlobStorageManagerAdapter.getPresignedUploadPartUrl` 強制檢核範圍 |
| **`bucket` 與 `objectKey`** | **後端資料庫**（由 Step 1 初始化時固化於 `s3_multipart_upload_session`） | `FileStorageCommandService.generatePresignedUploadPartUrl` 依 `uploadId` 查回並驗證狀態為 `INITIATED`，防止前端偽造路徑或跨日 Date Drift |
| **`uploadId`** | **底層 S3** 於 Step 1 `CreateMultipartUpload` 核發之總工作階段識別碼 | 同上，由 DB 驗證合法後帶入 `UploadPartRequest` |
| **主機網域（`Host`）** | **配置層** `s3.public-endpoint`（未設定則回退 `s3.endpoint`） | 搭配 `pathStyleAccess` 確保 Docker / K8s 外網瀏覽器驗簽一致 |
| **`X-Amz-Signature`** | **後端本機離線計算**（`S3Presigner.presignUploadPart` 使用 `SecretKey`） | 將 `PUT`、`bucket`、`objectKey`、`partNumber`、`uploadId` 與 `expiryMinutes` 一併簽章；若篡改 `partNumber`（如 1 改 2），S3 驗簽直接回 `403 SignatureDoesNotMatch`，達成**專片專用**隔離 |

---

## 6. 斷點續傳、孤兒分片清理與維運建議

### 6.1 斷點續傳（Resumable Upload）設計建議
若客戶端需支援重新整理頁面或斷網恢復後繼續上傳：
1. 前端於初始化後將 `(uploadId, fileId, fileFingerprint, chunkSize)` 與已完成分片的 `{partNumber: eTag}` 暫存於瀏覽器 `localStorage` / `IndexedDB`。
2. 恢復上傳時，檢查檔案指紋一致後，跳過已記錄 `eTag` 的分片，僅針對尚未完成的分片呼叫 `GET /parts/{partNumber}/presigned-url` 並續傳。
3. *(進階擴充)*：若需跨裝置續傳，未來可在 `BlobStorageManagerPort` 擴充 `listParts(bucket, objectKey, uploadId)` 呼叫 S3 `ListParts` API，直接向 S3 查詢已成功上傳的分片清單。

### 6.2 孤兒分片（Orphan / Incomplete Parts）治理
當使用者直接關閉瀏覽器或 App 閃退而未呼叫 `DELETE /api/v1/multipart-uploads/{uploadId}` 時，S3 伺服器上仍會保留未合併的分片資料並持續計費／佔用磁碟。建議採**雙層防護**：
1. **儲存層 Lifecycle 規則（強烈推薦，必設）**：於 RustFS / MinIO / AWS S3 Bucket 設定生命週期規則 `AbortIncompleteMultipartUpload`（例如 **1 ~ 7 天**自動清除未完成分片）。
2. **應用層定期清理排程（未來正式化時可補上）**：利用 `s3_multipart_upload_session` 的 `idx_s3_multipart_status` 索引，定期掃描超過 24 小時仍為 `INITIATED` 的工作階段，統一呼叫 `ManageMultipartUploadUseCase.abortMultipartUpload(uploadId)`，同步釋放 S3 空間與更新資料庫狀態。

### 6.3 建議分片切分與併發策略參考

| 檔案大小區間 | 建議上傳方式 | 建議單片大小 | 建議前端併發數 |
| :--- | :--- | :---: | :---: |
| `< 20 MB` | 單檔直傳（`POST /api/v1/files` 或單檔 Presigned PUT） | 不分片 | 1 |
| `20 MB ~ 100 MB` | 單檔 Presigned PUT 或分片上傳 | `5 MB ~ 10 MB` | 3 ~ 4 |
| `100 MB ~ 1 GB` | 分片上傳（Multipart Upload） | `10 MB ~ 20 MB` | 4 ~ 6 |
| `> 1 GB` | 分片上傳（Multipart Upload） | `20 MB ~ 50 MB` | 6 ~ 8 |

---

## 7. 常見問題排查指南

| 異常現象／錯誤 | 常見原因 | 排除方式 |
| :--- | :--- | :--- |
| 前端直傳成功（`200 OK`），但 JS 讀不到 `ETag` Header | S3 Bucket CORS 未暴露 `ETag` | 於 Bucket CORS 設定 `"ExposeHeaders": ["ETag"]` |
| 呼叫 `/complete` 時 S3 回報 `EntityTooSmall` | 非最後一個分片大小小於 **5 MB** | 確認前端除最後一片外每片均 `>= 5 * 1024 * 1024` bytes |
| 前端直傳分片時 RustFS / MinIO 回傳 `400` 或 `SignatureDoesNotMatch` | 1. Docker 內外網端點不同導致 `Host` 不符<br>2. SDK Checksum 標頭不相容<br>3. 客戶端時間偏移超過 ±15 分鐘 | 1. 設定 `s3.public-endpoint` 為前端實際連線主機<br>2. 確認 `s3.checksum-when-required=true`<br>3. 校準伺服器 NTP 時間 |
| 初始化回傳 `502`：`目標 Bucket 不存在` | 未先行手動建立 Bucket | 依 [bucket-setup-guide.md](../guide/bucket-setup-guide.md) 手動建立對應 Bucket |
| 重覆呼叫 `/complete` 或 `/parts/...` 回傳 `502` | 工作階段狀態已為 `COMPLETED` 或 `ABORTED` | 檢查 `s3_multipart_upload_session.status`，已結束工作階段不可重用，須重新初始化 |

---

## 8. 相關文件
- [Port-Adapter（六角形架構）設計文件](port-adapter-design.md)
- [S3 協議技術說明文件](../s3-protocol.md)
- [手動建立 Bucket 操作指南（RustFS & MinIO）](../guide/bucket-setup-guide.md)
- [大檔案分段上傳 API 測試情境](../testing/03-multipart-upload-scenarios.md)
- [端對端驗收劇本（含 12 MB 兩片合併實測）](../testing/04-e2e-verification-scenarios.md)
