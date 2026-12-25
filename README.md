# s3-module

基於 **Spring Boot 4.2.0**、**Java 21**、**Maven Wrapper**、**AWS SDK for Java v2 (S3)**、**SpringDoc OpenAPI 3**、**Lombok** 與 **H2** 建置的功能型半成型微服務。

本專案嚴格遵循 **六角形架構（Hexagonal Architecture / Ports & Adapters）＋ CQRS**，專注提供相容多數 S3 協議物件儲存（**RustFS、MinIO、AWS S3、Cloudflare R2、Ceph RGW** 等）的完整基礎設施能力，**尚未導入特定業務領域（故目前無 `domain/` 層）**，供未來各業務微服務直接作為基底擴充使用。

---

## 核心特性與四大上傳模式

| 模式 | 對應 API | 核心定位與適用場景 |
| :--- | :--- | :--- |
| **1. 單檔後端代傳** | `POST /api/v1/files`<br>`POST /api/v1/files/default` | 小檔案直傳；`/default` 專供單桶微服務（固定 `s3.default-bucket`，支援傳入 `tenantId`） |
| **2. 單桶預簽名直傳** | `POST /api/v1/files/presigned-upload`<br>`POST /api/v1/files/{fileId}/confirm` | **Valet Key Pattern**：控制面走後端、資料面直連 S3，零拷貝低延遲 |
| **3. 兩段式雙桶搬遷** | `POST /api/v1/files/staging/presigned-upload`<br>`POST /api/v1/files/{fileId}/bind` | **Staging Bucket ＋ TCC 三段式短交易**：先傳 `s3-temp-bucket`，表單提交後跨桶晉升至正式桶，內建 `@Version` 樂觀鎖、CAS 防併發、租戶防越權（IDOR）與逾時 `INITIALIZED` 補償排程 |
| **4. 大檔案分段上傳** | `/api/v1/multipart-uploads/**` | 支援 > 100 MB 至 5 TB 大檔前端切片並行直傳、單片重試、ETag 自動排序合併與主動中止清理 |

### 其他內建能力
- **泛 S3 跨廠商相容**：透過 `s3.path-style-access`、`s3.public-endpoint`（Docker/K8s 內外網簽章分離）與 `s3.checksum-when-required=true`（相容 AWS SDK v2.30+ 與 RustFS／MinIO／R2）。
- **多環境 Profile 切換**：內建 `rustfs` 與 `minio` 兩份設定檔，透過 `S3_PROVIDER` 環境變數或 `application.yml` 一鍵切換。
- **中文檔名與預覽防亂碼**：自動產出 RFC 5987 UTF-8 `Content-Disposition`，預覽模式自動為文字／Markdown／JSON／CSV／HTML／SVG 補齊 `charset=utf-8`。
- **安全路徑消毒與防跨日 Date Drift**：`ObjectKeyHelper` 過濾路徑穿越字元並以 `createdAt` 固化物件路徑。
- **強制手動建桶保護**：系統不自動建立 Bucket，目標桶未建立時明確回傳 `502 STORAGE_ERROR`；所有 Bucket 設定僅注入於 Application Service，不污染 Infrastructure 層。

---

## 技術棧

- **Java**: `21`（LTS，`maven-compiler-plugin` `<release>21</release>` 確保跨 JDK 一致編譯）
- **Framework**: Spring Boot `4.2.0`（`webmvc`、`validation`、`data-jpa`、`h2console`）
- **Object Storage**: AWS SDK for Java v2（`software.amazon.awssdk:s3`，BOM `2.61.4`）
- **API Documentation**: SpringDoc OpenAPI 3（`springdoc-openapi-starter-webmvc-ui:3.3.0`）
- **Database**: H2 Embedded Database + H2 Web Console（`/h2-console`）
- **Build & Tooling**: Apache Maven `3.9.16` via Maven Wrapper（`./mvnw` / `mvnw.cmd`）、Lombok（顯式配置 `annotationProcessorPaths`）、`spring-boot-configuration-processor`

---

## 快速啟動指南

### 1. 啟動物件儲存容器（RustFS 或 MinIO 二選一）

> 兩者 S3 API 皆綁定本機 `9000` Port，同一時間僅需啟動其中一個，並確認 `src/main/resources/application.yml` 的 `spring.profiles.active`（或環境變數 `S3_PROVIDER`）與實際容器一致。

```powershell
# 選項 A：RustFS（Console http://localhost:9001，帳密 rustfsadmin / rustfssecret123）
docker compose -f docker-compose/rustfs/docker-compose.yml up -d

# 選項 B：MinIO（Console http://localhost:9090，帳密 admin / admin123）
docker compose -f docker-compose/minio/docker-compose.yml up -d
```

### 2. 手動建立所需 Bucket

請依 [手動建立 Bucket 操作指南](doc/guide/bucket-setup-guide.md) 手動建立測試 Bucket（本系統不會自動建桶）：
- **`s3-test-bucket`**（必建）：預設與正式區 Bucket（`s3.default-bucket` / `s3.formal-bucket`）
- **`s3-temp-bucket`**（使用兩段式上傳時必建）：暫存區 Bucket（`s3.temp-bucket`，建議套用 24h Lifecycle Policy）

### 3. 編譯、測試與啟動服務

```powershell
# Windows (PowerShell / CMD)
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run
```

```bash
# macOS / Linux
./mvnw test
./mvnw spring-boot:run
```

啟動後可存取：
- **Swagger UI**：`http://localhost:8080/swagger-ui.html`
- **OpenAPI JSON**：`http://localhost:8080/v3/api-docs`
- **H2 Console**：`http://localhost:8080/h2-console`（JDBC URL：`jdbc:h2:mem:s3db`，User：`sa`，Password 留空）

---

## 專案分層架構（Hexagonal Architecture + CQRS）

```text
src/main/java/com/example/module
├── S3ModuleApplication.java               # Spring Boot 啟動入口
├── presentation/                          # 表現層（Inbound Adapters）
│   ├── controller/                        # FileStorageController, MultipartUploadController
│   ├── assembler/                         # FileStorageResourceAssembler（Resource <-> Command/DTO 防腐層）
│   ├── resource/in/                       # 純請求載體（V + N + Resource）
│   ├── resource/out/                      # 純回應載體（N + Ved + Resource）
│   └── advice/                            # GlobalExceptionHandler（400 / 404 / 502 標準錯誤格式）
├── application/                           # 應用層（UseCases, Ports, CQRS Services）
│   ├── port/in/                           # Inbound Ports（Upload/Get/Delete/Clone/Presigned/Bind/Multipart UseCases）
│   ├── port/out/                          # Outbound Ports（BlobStorageManagerPort, RepositoryPorts, ObjectKeyGeneratorPort）
│   ├── service/                           # FileStorageCommandService, TwoPhaseFileUploadCommandService, FileStorageQueryService
│   ├── status/                            # FileLifecycleStatus（統一生命週期狀態機列舉）
│   ├── command/                           # 寫入命令載體（V + N + Command）
│   ├── query/                             # 查詢條件載體（V + N + Query）
│   ├── dto/                               # 純資料結果載體（N + Gotten/Searched + Result）
│   └── exception/                         # FileNotFoundException, FileStorageException
├── infrastructure/                        # 基礎設施層（Outbound Adapters，package-private 封裝）
│   ├── adapter/s3/                        # S3BlobStorageManagerAdapter, ObjectKeyGeneratorAdapter
│   ├── adapter/persistence/               # ObjectMetadataRepositoryAdapter, MultipartUploadSessionRepositoryAdapter
│   ├── helper/                            # ObjectKeyHelper, S3AsyncFileHelper
│   └── persistence/                       # JPA Entities（*Entity）與 Spring Data Repositories
└── config/                                # 配置層（The Dirtiest Layer）
    ├── config/                            # S3ClientConfig, AsyncExecutorConfig, SchedulingConfig, OpenApiConfig
    └── properties/                        # S3Properties（s3.* 跨廠商相容設定）
```

---

## REST API 端點總覽

### 單檔管理、預簽名與兩段式上傳（`/api/v1/files`）

| HTTP 端點 | 說明 |
| :--- | :--- |
| `POST /api/v1/files` | 單檔後端直接上傳並寫入 `ACTIVE` 中繼資料（支援自訂 `tenantId`、`bucket`） |
| `POST /api/v1/files/default` | 單桶微服務專用上傳：固定導向 `s3.default-bucket`（`s3-test-bucket`），支援傳入 `tenantId` |
| `GET /api/v1/files` | 透過 `prefix` 與 `startAfter` 游標分頁列舉 Bucket 內物件鍵值 |
| `GET /api/v1/files/{fileId}` | 查詢檔案中繼資料 |
| `GET /api/v1/files/{fileId}/content` | 後端代理串流下載（`download=true`）或瀏覽器預覽（`download=false`） |
| `POST /api/v1/files/presigned-upload` | 單桶預簽名：簽發限時 PUT 直傳連結並建立 `PENDING_UPLOAD` 紀錄 |
| `POST /api/v1/files/{fileId}/confirm` | 單桶預簽名：核對 S3 物件存在後將狀態轉為 `ACTIVE` |
| `POST /api/v1/files/staging/presigned-upload` | 兩段式上傳（階段一）：強制簽發 `s3.temp-bucket` 暫存區 PUT 預簽名連結 |
| `POST /api/v1/files/{fileId}/bind` | 兩段式上傳（階段二）：三段式短交易跨桶搬遷（Temp → Formal）、防越權檢核並轉為 `ACTIVE` |
| `GET /api/v1/files/{fileId}/presigned-url` | 簽發直連 S3 的下載或瀏覽器預覽預簽名 GET 連結 |
| `POST /api/v1/files/{fileId}/clone` | S3 伺服器端同桶／跨桶複製並建立新檔案中繼資料 |
| `DELETE /api/v1/files/{fileId}` | 同步刪除 S3 實體物件與資料庫中繼資料 |

### 大檔案分段上傳（`/api/v1/multipart-uploads`）

| HTTP 端點 | 說明 |
| :--- | :--- |
| `POST /api/v1/multipart-uploads` | 初始化分段上傳並取得 `uploadId`（雙表建立 `INITIATED` / `PENDING_UPLOAD`） |
| `GET /api/v1/multipart-uploads/{uploadId}/parts/{partNumber}/presigned-url` | 簽發指定分片序號（`1 ~ 10000`）之專片專用 PUT 預簽名連結 |
| `POST /api/v1/multipart-uploads/{uploadId}/complete` | 依 `partNumber` 自動排序合併所有分片（雙表轉 `COMPLETED` / `ACTIVE`） |
| `DELETE /api/v1/multipart-uploads/{uploadId}` | 中止分段上傳、釋放 S3 暫存分片並標記雙表為 `ABORTED` |

---

## 跨 IDE 開發設定

本專案透過 `pom.xml`、Maven Wrapper、`.editorconfig` 與 `lombok.config` 做好跨 IDE 設定，確保於 **IntelliJ IDEA**、**VS Code**、**Eclipse / STS** 與純命令列皆可直接匯入、編譯與執行測試：
- **IntelliJ IDEA**：直接開啟 `pom.xml` 並確認啟用 `Annotation Processors`。
- **VS Code**：安裝 *Extension Pack for Java* 後直接開啟工作區資料夾。
- **Eclipse / STS**：`Import -> Existing Maven Projects`（若需編輯器即時補全請安裝 Lombok Agent）。

---

## 專案文件索引

### 基礎協議與維運指南
- [S3 協議技術說明文件](doc/s3-protocol.md)
- [手動建立 Bucket、CORS 與 Lifecycle Policy 指南（RustFS & MinIO）](doc/guide/bucket-setup-guide.md)

### 架構設計文件（`doc/architecture/`）
- [Port-Adapter（六角形架構）設計文件](doc/architecture/port-adapter-design.md)
- [CQRS 與輕量級 TCC / Saga 設計文件](doc/architecture/cqrs-and-saga-design.md)
- [持久化實體（Entity）與資料模型設計文件](doc/architecture/entity-design.md)
- [預簽名直傳與下載架構設計（Valet Key Pattern 與四大上傳選型）](doc/architecture/presigned-url-design.md)
- [兩段式檔案上傳模式架構分析與落地設計](doc/architecture/two-phase-file-upload-analysis.md)
- [S3 分片上傳（Multipart Upload）機制與流程設計](doc/architecture/multipart-upload-design.md)

### API 測試情境與實戰劇本（`doc/testing/`）
- [API 測試情境總覽與測試前必做清單（Pre-Test Checklist）](doc/testing/00-api-test-scenarios.md)
- [分冊一：單檔存取與管理 API 測試情境](doc/testing/01-object-crud-scenarios.md)
- [分冊二：預簽名直傳、確認與預覽下載測試情境](doc/testing/02-presigned-url-scenarios.md)
- [分冊三：大檔案分段上傳 API 測試情境](doc/testing/03-multipart-upload-scenarios.md)
- [分冊三（實戰範例）：`CAR.psd`（25.83 MB）3 片分段上傳專屬劇本](doc/testing/03b-multipart-upload-car-psd-scenarios.md)
- [分冊四：端對端整合驗收劇本](doc/testing/04-e2e-verification-scenarios.md)
- [分冊五：兩段式檔案上傳與正式綁定測試情境](doc/testing/05-two-phase-upload-scenarios.md)
