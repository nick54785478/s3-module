# Port-Adapter（六角形架構）設計文件

## 1. 文件目的與專案定位

本文件說明 `s3-module`（基礎套件 `com.example.module`）現行採用的 **六角形架構（Hexagonal Architecture / Ports & Adapters）** 與 **CQRS** 設計，涵蓋各分層邊界、Inbound／Outbound Port 合約、Adapter 實作策略、資料流時序與例外轉換規則。

### 專案定位
- **功能型半成型微服務**：具備完整可獨立執行的 Web API、OpenAPI 3 文件、H2／JPA 持久化與泛 S3 協議儲存能力（相容 AWS S3、MinIO、RustFS、Cloudflare R2、Ceph RGW 等），**尚未導入特定領域規則（故目前無 `domain/` 層）**。
- **依賴反轉原則**：所有外部技術（HTTP、AWS SDK v2、JPA/H2）皆向內依賴 `application/port/` 所定義的抽象合約；`application/` 層嚴格維持零技術框架依賴。

---

## 2. 整體六角形架構總覽

```mermaid
flowchart LR
    subgraph Client["外部呼叫端"]
        FE["前端 / 呼叫方微服務"]
    end

    subgraph Presentation["Presentation Layer (Inbound Adapters)"]
        OC["FileStorageController"]
        MC["MultipartUploadController"]
        ASM["FileStorageResourceAssembler"]
        GEH["GlobalExceptionHandler"]
    end

    subgraph Application["Application Layer (Core & Ports)"]
        subgraph InPorts["Inbound Ports (port/in)"]
            U1["UploadFileUseCase"]
            U2["GetFileUseCase"]
            U3["DeleteFileUseCase"]
            U4["CloneFileUseCase"]
            U5["GeneratePresignedUrlUseCase"]
            U6["ManageMultipartUploadUseCase"]
            U7["BindFileUseCase"]
        end

        subgraph Services["CQRS Services (service)"]
            CMD["FileStorageCommandService"]
            CMD2["TwoPhaseFileUploadCommandService"]
            QRY["FileStorageQueryService"]
        end

        subgraph OutPorts["Outbound Ports (port/out)"]
            P1["BlobStorageManagerPort"]
            P2["ObjectKeyGeneratorPort"]
            P3["FileMetadataRepositoryPort"]
            P4["MultipartUploadSessionRepositoryPort"]
        end
    end

    subgraph Infrastructure["Infrastructure Layer (Outbound Adapters)"]
        A1["S3BlobStorageManagerAdapter"]
        A2["ObjectKeyGeneratorAdapter"]
        A3["ObjectMetadataRepositoryAdapter"]
        A4["MultipartUploadSessionRepositoryAdapter"]
        H1["S3AsyncFileHelper & ObjectKeyHelper"]
        JPA["JPA Entities & Repositories"]
    end

    subgraph External["外部基礎設施"]
        S3["S3 協議物件儲存 (AWS S3 / MinIO / RustFS / R2)"]
        DB["關聯式資料庫 (H2 / RDBMS)"]
    end

    FE --> OC
    FE --> MC
    OC --> ASM
    MC --> ASM
    OC --> U1 & U2 & U3 & U4 & U5 & U7
    MC --> U6

    U1 & U3 & U4 & U5 & U6 -.->|implemented by| CMD
    U7 -.->|implemented by| CMD2
    U2 -.->|implemented by| QRY

    CMD --> P1 & P2 & P3 & P4
    CMD2 --> P1 & P2 & P3
    QRY --> P1 & P3

    A1 -.->|implements| P1
    A2 -.->|implements| P2
    A3 -.->|implements| P3
    A4 -.->|implements| P4

    A1 --> H1
    A2 --> H1
    A3 --> JPA
    A4 --> JPA

    A1 --> S3
    JPA --> DB
```

---

## 3. 套件結構與架構邊界規範

```text
com.example.module
├── S3ModuleApplication.java                     # Spring Boot 4.2 啟動入口
├── presentation/                                # 表現層（Inbound Adapters）
│   ├── controller/                              # REST Controllers（僅做路由與委派）
│   ├── assembler/                               # Resource <-> Command / Query / DTO 防腐轉換器
│   ├── resource/in/                             # 純請求載體（V + N + Resource）
│   ├── resource/out/                            # 純回應載體（N + Ved + Resource）
│   └── advice/                                  # 全域例外轉換（GlobalExceptionHandler）
├── application/                                 # 應用層（UseCases、Ports、CQRS Services）
│   ├── port/in/                                 # Inbound Ports（*UseCase，含 BindFileUseCase）
│   ├── port/out/                                # Outbound Ports（*Port / *RepositoryPort）
│   ├── service/                                 # FileStorageCommandService, TwoPhaseFileUploadCommandService, FileStorageQueryService
│   ├── status/                                  # FileLifecycleStatus（統一生命週期狀態機列舉）
│   ├── command/                                 # 寫入命令載體（V + N + Command）
│   ├── query/                                   # 查詢條件載體（V + N + Query）
│   ├── dto/                                     # 純資料結果載體（N + Gotten/Searched + Result）
│   └── exception/                               # 應用層標準例外（FileNotFoundException, FileStorageException）
├── infrastructure/                              # 基礎設施層（Outbound Adapters）
│   ├── adapter/s3/                              # S3 物件儲存與 Key 產生適配器（package-private）
│   ├── adapter/persistence/                     # JPA 儲存庫適配器（package-private）
│   ├── helper/                                  # 技術輔助元件（S3AsyncFileHelper, ObjectKeyHelper）
│   └── persistence/
│       ├── object/                              # ObjectMetadataEntity & ObjectMetadataJpaRepository
│       └── multipart/                           # MultipartUploadSessionEntity & MultipartUploadSessionJpaRepository
└── config/                                      # 配置層（The Dirtiest Layer：統一組裝外部框架 Bean）
    ├── config/                                  # S3ClientConfig, AsyncExecutorConfig, SchedulingConfig, OpenApiConfig
    └── properties/                              # S3Properties（s3.* 外部化參數，跨廠商相容開關）
```

### 核心邊界守則
1. **Port 純淨度**：所有 `port/in/` 與 `port/out/` 介面嚴禁出現技術物件（如 `MultipartFile`、`HttpServletRequest`、`S3Client`、`ObjectMetadataEntity`），僅傳遞純 Java 型別、Command、Query 與 Result DTO。
2. **純資料載體與防腐轉換分離**：`resource/in/`、`resource/out/` 與 `application/dto/` 均為 Java `record` 純載體，不內含 `toCommand()` / `fromResult()` 方法；轉換職責集中於 `FileStorageResourceAssembler`（表現層）與各 `RepositoryAdapter`（基礎設施層）。
3. **封裝基礎設施實作**：所有 Outbound Adapter（`S3BlobStorageManagerAdapter`、`ObjectKeyGeneratorAdapter`、`ObjectMetadataRepositoryAdapter`、`MultipartUploadSessionRepositoryAdapter`）皆宣告為 **package-private**，對外僅透過對應的 `port/out/` 介面暴露能力。

---

## 4. Inbound Ports 與 Inbound Adapters 對應總表

### 4.1 物件存取與預簽名端點（`FileStorageController`，`/api/v1/files`）

| HTTP 端點 | 請求／回應載體 | Inbound Port（UseCase） | 實作 Service（CQRS） | 說明 |
| :--- | :--- | :--- | :--- | :--- |
| `POST /api/v1/files` | `MultipartFile` → `FileUploadedResource` | `UploadFileUseCase.uploadFile` | `FileStorageCommandService` | 後端直傳 S3 並建立 `ACTIVE` 中繼資料 |
| `POST /api/v1/files/default` | `MultipartFile` + `tenantId`（選填）→ `FileUploadedResource` | `UploadFileUseCase.uploadFileToDefaultBucket` | `FileStorageCommandService` | 單桶微服務專用上傳：固定由 Application Service 導向 `s3.default-bucket`（`s3-test-bucket`），支援傳入 `tenantId` 參數 |
| `POST /api/v1/files/presigned-upload` | `GeneratePresignedUploadResource` → `PresignedUrlGeneratedResource` | `GeneratePresignedUrlUseCase.generatePresignedUploadUrl` | `FileStorageCommandService` | 建立 `PENDING_UPLOAD` 紀錄並簽發 PUT 預簽名網址 |
| `POST /api/v1/files/{fileId}/confirm` | `ConfirmFileUploadResource` → `FileRetrievedResource` | `UploadFileUseCase.confirmPresignedUpload` | `FileStorageCommandService` | 單桶模式：驗證 S3 物件已存在並將狀態轉為 `ACTIVE` |
| `POST /api/v1/files/staging/presigned-upload` | `GenerateStagingPresignedUploadResource` → `PresignedUrlGeneratedResource` | `BindFileUseCase.generateStagingPresignedUploadUrl` | `TwoPhaseFileUploadCommandService` | 兩段式上傳階段一：強制簽發 `s3.temp-bucket` 暫存區 PUT 預簽名網址 |
| `POST /api/v1/files/{fileId}/bind` | `BindFileResource` → `FileBoundResource` | `BindFileUseCase.bindFile` | `TwoPhaseFileUploadCommandService` | 兩段式上傳階段二：三段式短交易跨桶搬遷（Temp → Formal）並轉為 `ACTIVE` |
| `GET /api/v1/files/{fileId}` | PathVar → `FileRetrievedResource` | `GetFileUseCase.getFileMetadata` | `FileStorageQueryService` | 依 `fileId` 查詢持久化中繼資料 |
| `GET /api/v1/files/{fileId}/content` | PathVar → `ResponseEntity<Resource>` | `GetFileUseCase.downloadFile` | `FileStorageQueryService` | 代理串流下載／預覽（附 RFC 5987 UTF-8 檔名標頭） |
| `GET /api/v1/files` | QueryParams → `FileListedResource` | `GetFileUseCase.listFiles` | `FileStorageQueryService` | 依前綴與 `startAfter` 游標分頁列舉 S3 物件 |
| `GET /api/v1/files/{fileId}/presigned-url` | QueryParams → `PresignedUrlGeneratedResource` | `GeneratePresignedUrlUseCase.generatePresignedDownloadUrl` | `FileStorageCommandService` | 簽發 GET 下載或預覽預簽名網址（含 UTF-8 防亂碼） |
| `POST /api/v1/files/{fileId}/clone` | `CloneFileResource` → `FileClonedResource` | `CloneFileUseCase.cloneFile` | `FileStorageCommandService` | S3 伺服器端同桶／跨桶複製並建立新中繼資料 |
| `DELETE /api/v1/files/{fileId}` | PathVar → `204 No Content` | `DeleteFileUseCase.deleteFile` | `FileStorageCommandService` | 同步刪除 S3 實體物件與資料庫中繼資料 |

### 4.2 大檔案分段上傳端點（`MultipartUploadController`，`/api/v1/multipart-uploads`）

| HTTP 端點 | 請求／回應載體 | Inbound Port（UseCase） | 實作 Service | 說明 |
| :--- | :--- | :--- | :--- | :--- |
| `POST /api/v1/multipart-uploads` | `InitiateMultipartUploadResource` → `MultipartUploadInitiatedResource` | `ManageMultipartUploadUseCase.initiateMultipartUpload` | `FileStorageCommandService` | 初始化 S3 分段上傳，建立 `INITIATED` 工作階段與 `PENDING_UPLOAD` 中繼資料 |
| `GET /api/v1/multipart-uploads/{uploadId}/parts/{partNumber}/presigned-url` | PathVar → `PresignedUrlGeneratedResource` | `ManageMultipartUploadUseCase.generatePresignedUploadPartUrl` | `FileStorageCommandService` | 檢核工作階段為 `INITIATED` 後簽發分片 PUT 預簽名網址 |
| `POST /api/v1/multipart-uploads/{uploadId}/complete` | `CompleteMultipartUploadResource` → `MultipartUploadCompletedResource` | `ManageMultipartUploadUseCase.completeMultipartUpload` | `FileStorageCommandService` | 依 `partNumber` 排序提交 ETag 合併物件，狀態轉為 `COMPLETED` / `ACTIVE` |
| `DELETE /api/v1/multipart-uploads/{uploadId}` | PathVar → `204 No Content` | `ManageMultipartUploadUseCase.abortMultipartUpload` | `FileStorageCommandService` | 通知 S3 清理暫存分片並標記工作階段與中繼資料為 `ABORTED` |

---

## 5. Outbound Ports 與 Outbound Adapters 設計詳解

### 5.1 `BlobStorageManagerPort` ← `S3BlobStorageManagerAdapter`
- **所在套件**：Port 於 `application.port.out`；Adapter 於 `infrastructure.adapter.s3`（package-private）。
- **技術實作**：完全基於 **AWS SDK for Java v2**（`S3Client` + `S3Presigner`），搭配 `S3AsyncFileHelper`（由 `s3AsyncExecutor` 執行緒池驅動非同步批次複製）。
- **涵蓋能力與設計重點**：
  1. **Bucket 與存在性檢查**：`checkBucketExists`、`createBucketIfNotExists`（處理併發 `BucketAlreadyOwnedByYouException`）、`doesObjectExist`（**僅對 404 / `NoSuchKeyException` 回傳 `false`**，403 或網路故障明確拋出 `FileStorageException`，避免誤判）。
  2. **單檔存取與預覽防亂碼**：`uploadFile`、`downloadFile`、`deleteFile`；針對 `.md`、`.txt`、`.json`、`.csv`、`.html`、`.xml`、`.svg` 與 `text/*` 自動附加 `charset=utf-8`，避免瀏覽器在 Windows 繁中環境退回 MS950 亂碼。
  3. **精準分頁與批次刪除**：
     - `listFiles` 使用 `listFilesV2Paginator` 取回全量並過濾 0 位元組目錄標記。
     - `listPagedFiles` 直接採用 `ListObjectsV2Response.isTruncated()` 判斷 `hasMore`。
     - `deleteFilesByPrefix` 強制禁止空白前綴，並採用 S3 原生 `deleteFiles` 以每批最多 1,000 筆執行批次刪除，且檢核 `response.hasErrors()` 不吞部分失敗。
  4. **單檔與分段預簽名**：`getPresignedUploadUrl`、`getPresignedDownloadUrl`（支援 RFC 5987 `filename*=UTF-8''...` 與 `inline` / `attachment`）、`getPresignedUploadPartUrl`。
  5. **分段上傳**：`initiateMultipartUpload`（自動帶入推導之 `contentType`）、`completeMultipartUpload`（自動依 `partNumber` 遞增排序並修剪 ETag）、`abortMultipartUpload`。

### 5.2 `ObjectKeyGeneratorPort` ← `ObjectKeyGeneratorAdapter`
- **所在套件**：Port 於 `application.port.out`；Adapter 於 `infrastructure.adapter.s3`（package-private），委派 `ObjectKeyHelper`。
- **設計重點**：
  - 產生統一結構鍵值：`{safeTenantId}/{yyyy/MM/dd}/{fileId}_{safeFileName}`。
  - **防跨日 Date Drift**：嚴格以傳入之 `createdAt` 作為日期分層基準，確保上傳、查詢、對帳與刪除推導路徑一致。
  - **路徑穿越消毒**：剝離 `/` 與 `\` 前綴，遞迴消除 `..`、過濾非法字元，保留中文字、英數字、`.`、`-` 與 `_`。

### 5.3 `FileMetadataRepositoryPort` ← `ObjectMetadataRepositoryAdapter`
- **所在套件**：Port 於 `application.port.out`；Adapter 於 `infrastructure.adapter.persistence`（package-private）。
- **持久化實體**：`ObjectMetadataEntity`（資料表 `s3_object_metadata`，含 `@Version` 樂觀鎖、`target_bucket` 欄位，索引 `idx_s3_object_bucket_key`、`idx_s3_object_tenant`、`idx_s3_object_status_updated`）與 `ObjectMetadataJpaRepository`。
- **合約方法**：`save(FileGottenResult)`、`findByFileId(String)`、`deleteByFileId(String)`、`tryTransitionStatus(...)`（原子 CAS 狀態轉換）、`tryCompleteBinding(...)`（原子完成綁定切換正式桶）、`findStaleByStatus(...)`（逾時搬遷對帳查詢）。

### 5.4 `MultipartUploadSessionRepositoryPort` ← `MultipartUploadSessionRepositoryAdapter`
- **所在套件**：Port 於 `application.port.out`；Adapter 於 `infrastructure.adapter.persistence`（package-private）。
- **持久化實體**：`MultipartUploadSessionEntity`（資料表 `s3_multipart_upload_session`，索引 `idx_s3_multipart_file_id`、`idx_s3_multipart_status`）與 `MultipartUploadSessionJpaRepository`。
- **合約方法**：`save(MultipartUploadGottenResult)`、`findByUploadId(String)`。

---

## 6. 核心流程時序圖

### 6.1 預簽名直傳與確認流程（Presigned Upload + Confirm）

```mermaid
sequenceDiagram
    actor Client as 前端客戶端
    participant Ctrl as FileStorageController
    participant Cmd as FileStorageCommandService
    participant S3Port as S3BlobStorageManagerAdapter
    participant Repo as ObjectMetadataRepositoryAdapter
    participant S3 as S3 物件儲存 (MinIO/RustFS/AWS)

    Client->>Ctrl: POST /api/v1/files/presigned-upload
    Ctrl->>Cmd: generatePresignedUploadUrl(command)
    Cmd->>S3Port: createBucketIfNotExists(bucket)
    Cmd->>S3Port: getPresignedUploadUrl(bucket, key, expiry)
    S3Port-->>Cmd: SigV4 PUT URL (離線簽章)
    Cmd->>Repo: save(status = PENDING_UPLOAD)
    Cmd-->>Ctrl: PresignedUrlGottenResult
    Ctrl-->>Client: 201 Created (fileId, url)

    Client->>S3: HTTP PUT (直接上傳檔案本體至預簽名 URL)
    S3-->>Client: 200 OK (ETag)

    Client->>Ctrl: POST /api/v1/files/{fileId}/confirm
    Ctrl->>Cmd: confirmPresignedUpload(fileId, contentLength)
    Cmd->>Repo: findByFileId(fileId)
    Cmd->>S3Port: doesObjectExist(bucket, key)
    S3Port->>S3: HEAD /{bucket}/{key}
    S3-->>S3Port: 200 OK
    Cmd->>Repo: save(status = ACTIVE, contentLength)
    Ctrl-->>Client: 200 OK (FileRetrievedResource)
```

### 6.2 大檔案分段上傳流程（Multipart Upload）

```mermaid
sequenceDiagram
    actor Client as 前端客戶端
    participant Ctrl as MultipartUploadController
    participant Cmd as FileStorageCommandService
    participant S3Port as S3BlobStorageManagerAdapter
    participant SessionRepo as MultipartUploadSessionRepositoryAdapter
    participant MetaRepo as ObjectMetadataRepositoryAdapter
    participant S3 as S3 物件儲存

    Client->>Ctrl: POST /api/v1/multipart-uploads
    Ctrl->>Cmd: initiateMultipartUpload(command)
    Cmd->>S3Port: initiateMultipartUpload(bucket, key, contentType)
    S3Port->>S3: POST /{bucket}/{key}?uploads
    S3-->>S3Port: uploadId
    Cmd->>MetaRepo: save(status = PENDING_UPLOAD)
    Cmd->>SessionRepo: save(status = INITIATED)
    Ctrl-->>Client: 201 Created (uploadId, fileId)

    loop 每個分片 N (1..K，可並行)
        Client->>Ctrl: GET /api/v1/multipart-uploads/{uploadId}/parts/{N}/presigned-url
        Ctrl->>Cmd: generatePresignedUploadPartUrl(query)
        Cmd->>SessionRepo: findByUploadId(uploadId) [檢核 INITIATED]
        Cmd->>S3Port: getPresignedUploadPartUrl(...)
        Ctrl-->>Client: 200 OK (partUrl)
        Client->>S3: HTTP PUT 分片資料至 partUrl
        S3-->>Client: 200 OK (ETag_N)
    end

    Client->>Ctrl: POST /api/v1/multipart-uploads/{uploadId}/complete (partETags)
    Ctrl->>Cmd: completeMultipartUpload(command)
    Cmd->>S3Port: completeMultipartUpload(bucket, key, uploadId, partETags)
    S3Port->>S3: POST /{bucket}/{key}?uploadId={uploadId}
    S3-->>S3Port: 200 OK
    Cmd->>MetaRepo: save(status = ACTIVE)
    Cmd->>SessionRepo: save(status = COMPLETED)
    Ctrl-->>Client: 200 OK (MultipartUploadCompletedResource)
```

---

## 7. 狀態機與全域例外轉換

### 7.1 狀態演進規則
- **物件中繼資料（`s3_object_metadata.status`，統一對應 `FileLifecycleStatus`）**：
  - 單檔直接上傳：`ACTIVE`
  - 單桶預簽名上傳／分段上傳：`PENDING_UPLOAD` → 確認或合併成功轉 `ACTIVE`；分段中止轉 `ABORTED`
  - 兩段式雙桶暫存上傳：`PENDING_UPLOAD` → `INITIALIZED`（TX1 原子 CAS）→ `ACTIVE`（TX2 搬遷成功）或 `FAILED`（搬遷失敗保留暫存檔，可重試再進 `INITIALIZED`）
- **分段上傳工作階段（`s3_multipart_upload_session.status`）**：
  - `INITIATED` → `COMPLETED`（合併成功）或 `ABORTED`（主動中止）
  - 非 `INITIATED` 狀態（已 `COMPLETED` 或 `ABORTED`）若再次請求簽發分片、合併或中止，一律拒絕並拋出 `FileStorageException`。

### 7.2 全域例外對應（`GlobalExceptionHandler`）

| 例外類型 | HTTP 狀態碼 | 錯誤代碼（`ErrorOccurredResource.code`） | 典型觸發情境 |
| :--- | :--- | :--- | :--- |
| `FileNotFoundException` | `404 Not Found` | `FILE_NOT_FOUND` | 查無 `fileId` 或 `uploadId` |
| `MethodArgumentNotValidException` / `IllegalArgumentException` | `400 Bad Request` | `INVALID_REQUEST` | Request Resource 欄位驗證失敗、缺少必填參數或租戶歸屬不符（IDOR 防護） |
| `FileStorageException` | `502 Bad Gateway` | `STORAGE_ERROR` | 底層 S3 操作異常、Bucket 未建立、權限不足（403）、工作階段／生命週期狀態不合法或預簽名尚未上傳 |

---

## 8. Configuration Layer 與跨 S3 供應商切換指南

所有技術組裝集中於 `com.example.module.config`：
- **`S3Properties`（前綴 `s3.*`）**與 **`S3ClientConfig`**：
  - `public-endpoint`：當服務運行於 Docker／Kubernetes 內網（後端連 `http://rustfs:9000`）而瀏覽器須由外部網址（如 `https://s3.example.com`）直傳時，`S3Presigner` 會優先採用 `public-endpoint` 進行 SigV4 簽章，避免 Host Header 不符導致簽章失效。
  - `checksum-when-required`：預設 `true`，將 AWS SDK v2 設定為 `RequestChecksumCalculation.WHEN_REQUIRED` 與 `ResponseChecksumValidation.WHEN_REQUIRED`，解決 SDK 2.30+ 與 RustFS／MinIO／R2 的 Flexible Checksum 相容性問題。
  - 憑證策略：設定 `access-key` 與 `secret-key` 時採 `StaticCredentialsProvider`；留空則自動回退 `DefaultCredentialsProvider`（支援 AWS IAM Role / IRSA）。

| 目標儲存服務 | `endpoint` | `region` | `path-style-access` | `checksum-when-required` |
| :--- | :--- | :--- | :--- | :--- |
| **MinIO / RustFS（自架）** | `http://localhost:9000` | `us-east-1` | `true` | `true` |
| **AWS S3** | *(留空)* | `ap-northeast-1`（依實際區域） | `false` | `false` 或 `true` |
| **Cloudflare R2** | `https://<account-id>.r2.cloudflarestorage.com` | `auto` | `true` | `true` |
| **阿里雲 OSS / 騰訊雲 COS** | `https://oss-ap-northeast-1.aliyuncs.com` | 對應區域 | `false` | `true` |

---

## 9. 未來演進為正式業務微服務之建議與備註

1. **導入 Domain Layer 的無痛接入方式**：
   - 未來加上特定業務規則（如租戶配額、檔案綁定／解綁、審核狀態或領域事件）時，可新增 `com.example.module.domain.<aggregate>/`（純 Java，零框架與 Lombok 依賴）。
   - 現有的 `application/port/out/` 與 `infrastructure/adapter/`（S3 與 JPA）**完全無需改寫**，僅需在 `application/service/` 內改為協調 Domain Aggregate 與既有 Outbound Ports 即可。
2. **現有未接線之預留載體備註**：
   - 目前 `application/command/` 與 `application/dto/` 中存在數個供未來業務擴充預留、尚未接入現行 UseCase 的類別：`FileBoundCommand`、`FileDeletedCommand`、`MultipartUploadCommand`、`PresignedUrlCommand`、`UploadFileCommand`、`MultipartUploadInitiatedResult`、`PresignedUrlGeneratedResult`。
   - **架構提醒**：其中 `UploadFileCommand` 目前直接持有 `org.springframework.web.multipart.MultipartFile`，後續接線至 `port/in/` 或 `port/out/` 時，建議比照現行 `StoreFileCommand`／`UploadFileContentCommand` 改為純 Java 串流欄位，以維持 Port 層與 Spring Web 技術解耦。
