# 通用 S3 微服務物件儲存模組（S3 Module）

[![Java](https://img.shields.io/badge/Java-21-orange)](#專案結構與技術細節)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-brightgreen)](#專案結構與技術細節)
[![Protocol](https://img.shields.io/badge/Protocol-S3%20%2F%20AWS%20SDK%20v2-blue)](#系統架構一圖看懂)
[![Storage](https://img.shields.io/badge/Storage-RustFS%20%2F%20MinIO%20%2F%20AWS%20S3-red)](#3-步驟快速啟動)
[![Architecture](https://img.shields.io/badge/Architecture-Hexagonal%20%2F%20CQRS%20%2F%20TCC-purple)](#系統架構一圖看懂)  
[![API Docs](https://img.shields.io/badge/API%20Docs-SpringDoc%20OpenAPI%203-blue)](#3-步驟快速啟動)
[![Tests](https://img.shields.io/badge/Tests-46%20%2F%2046%20Passing-brightgreen)](#3-步驟快速啟動)

> **泛 S3 協議物件儲存半成型微服務（非 SDK）** — 開箱即用的檔案存取基礎設施服務，完整封裝 **RustFS、MinIO、AWS S3、Cloudflare R2、Ceph RGW** 等 S3 相容儲存能力；刻意保留無 `domain/` 層的純淨邊界，讓後續業務微服務可直接作為基底擴充商業邏輯。

**快速導覽**：[架構總覽](#系統架構一圖看懂) · [4 大上傳模式選型](#4-大上傳模式快速選型) · [3 步驟快速啟動](#3-步驟快速啟動) · [API 端點一覽](#rest-api-端點一覽) · [文件導覽地圖](#文件導覽地圖)

---

## 系統架構一圖看懂

嚴格遵循 **六角形架構（Ports & Adapters）＋ 應用層 CQRS ＋ 輕量級 TCC / Saga 狀態機**，控制面走 Spring Boot，大檔案資料面直連 S3：

```mermaid
flowchart LR
    Client["呼叫端 (Browser / App / 微服務)"]

    subgraph App["s3-module (:8080) - 控制面"]
        direction TB
        Pre["Presentation Layer: Controllers + ResourceAssembler"]
        subgraph Core["Application Layer (CQRS)"]
            Cmd["Command 側: FileStorageCommandService & TwoPhaseFileUploadCommandService"]
            Qry["Query 側: FileStorageQueryService (readOnly)"]
        end
        Infra["Infrastructure Layer (package-private Adapters): S3 & JPA"]
        Pre --> Cmd & Qry
        Cmd & Qry --> Infra
    end

    S3["S3 物件儲存 (:9000) - 資料面 (RustFS / MinIO / AWS S3)"]
    DB["RDBMS (H2 / PostgreSQL / MySQL)"]

    Client -->|"輕量 JSON / 表單控制"| Pre
    Client ==>|"大檔案直傳 PUT / 預覽下載 GET"| S3
    Infra --> S3
    Infra --> DB
```

### 核心設計亮點
- **一鍵切換 S3 後端**：內建 `rustfs` 與 `minio` Profile（透過 `S3_PROVIDER` 或 `application.yml` 切換），支援 `public-endpoint` 內外網簽章分離與 `checksum-when-required` 跨廠商相容。
- **跨系統一致性（TCC / Saga）**：兩段式上傳採三段式短交易（`TX1` 原子 CAS `INITIALIZED` → 交易外 `Copy + Delete` → `TX2` 寫入 `ACTIVE`/`FAILED`）＋ `@Version` 樂觀鎖 ＋ 排程逾時對帳補償。
- **安全與防呆內建**：`ObjectKeyHelper` 路徑穿越消毒與防跨日 Date Drift、租戶防越權（IDOR）、RFC 5987 中文檔名與 UTF-8 預覽防亂碼、強制手動建桶不誤建髒桶。

---

## 4 大上傳模式快速選型

| 需求場景 | 建議模式 | 流量經過後端 | 正式桶隔離 | 對應 API |
| :--- | :--- | :---: | :---: | :--- |
| **< 10 MB 小檔 / 內部微服務直傳** | **1. 後端單檔代傳** | 是 | 單桶 | `POST /api/v1/files`<br>`POST /api/v1/files/default` *(單桶固定 Bucket)* |
| **前端直傳、追求零拷貝低延遲** | **2. 單桶預簽名直傳** | **否（直連 S3）** | 單桶狀態機 | `POST /api/v1/files/presigned-upload`<br>`POST /api/v1/files/{fileId}/confirm` |
| **對外公開表單、防棄單污染正式桶** | **3. 兩段式雙桶搬遷** | **否（直連 S3）** | **雙桶實體隔離** | `POST /api/v1/files/staging/presigned-upload`<br>`POST /api/v1/files/{fileId}/bind` |
| **> 100 MB ～ 5 TB 影音／備份大檔** | **4. 大檔案分段上傳** | **否（並行直連）** | 分片暫存合併 | `POST /api/v1/multipart-uploads` 全套端點 |

---

## 3 步驟快速啟動

### Step 1：啟動 S3 儲存容器（二選一，勿同時啟動以免 `:9000` 衝突）

| 儲存後端 | 啟動指令 | Profile | Web Console | 帳密 |
| :--- | :--- | :---: | :--- | :--- |
| **RustFS** | `docker compose -f docker-compose/rustfs/docker-compose.yml up -d` | `rustfs` | `http://localhost:9001` | `rustfsadmin` / `rustfssecret123` |
| **MinIO** | `docker compose -f docker-compose/minio/docker-compose.yml up -d` | `minio` | `http://localhost:9090` | `admin` / `admin123` |

> 請確認 [application.yml](src/main/resources/application.yml) 的 `spring.profiles.active`（或環境變數 `S3_PROVIDER`）與實際啟動的容器一致。

### Step 2：手動建立測試 Bucket（本系統不會自動建桶）

至 RustFS / MinIO Console 或以 AWS CLI 建立以下 Bucket（詳見 [手動建桶指南](doc/guide/bucket-setup-guide.md)）：
- **`s3-test-bucket`**（**必建**）：預設與正式區主桶（`s3.default-bucket` / `s3.formal-bucket`）
- **`s3-temp-bucket`**（**測兩段式時必建**）：暫存隔離桶（`s3.temp-bucket`，建議套用 24h Lifecycle Policy）

### Step 3：啟動應用程式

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

| 服務入口 | 網址 | 備註 |
| :--- | :--- | :--- |
| **Swagger UI** | `http://localhost:8080/swagger-ui.html` | 線上瀏覽與測試所有 API |
| **OpenAPI JSON** | `http://localhost:8080/v3/api-docs` | OpenAPI 3.0 規格定義 |
| **H2 Console** | `http://localhost:8080/h2-console` | JDBC URL：`jdbc:h2:mem:s3db` · User：`sa` · Password 留空 |

---

## REST API 端點一覽

### 單檔管理、預簽名與兩段式上傳（`/api/v1/files`）

| Method | 路徑 | 用途 |
| :---: | :--- | :--- |
| `POST` | `/api/v1/files` | 單檔直接上傳（支援自訂 `tenantId`、`bucket`） |
| `POST` | `/api/v1/files/default` | 單桶微服務專用上傳（固定 `s3.default-bucket`，支援傳入 `tenantId`） |
| `GET` | `/api/v1/files` | 依 `prefix` 與 `startAfter` 游標分頁列舉 Bucket 物件鍵值 |
| `GET` | `/api/v1/files/{fileId}` | 查詢檔案中繼資料 |
| `GET` | `/api/v1/files/{fileId}/content` | 後端代理串流下載（`download=true`）或瀏覽器預覽（`download=false`） |
| `POST` | `/api/v1/files/presigned-upload` | 單桶預簽名：簽發 PUT 直傳網址（DB 記為 `PENDING_UPLOAD`） |
| `POST` | `/api/v1/files/{fileId}/confirm` | 單桶預簽名：核對 S3 存在性並轉為 `ACTIVE` |
| `POST` | `/api/v1/files/staging/presigned-upload` | 兩段式階段一：強制簽發 `s3-temp-bucket` 預簽名 PUT 網址 |
| `POST` | `/api/v1/files/{fileId}/bind` | 兩段式階段二：跨桶搬遷（Temp → Formal）、防越權並轉 `ACTIVE` |
| `GET` | `/api/v1/files/{fileId}/presigned-url` | 簽發直連 S3 的預覽或下載 GET 網址（附 UTF-8 防亂碼） |
| `POST` | `/api/v1/files/{fileId}/clone` | S3 伺服器端同桶／跨桶複製並建立新中繼資料 |
| `DELETE` | `/api/v1/files/{fileId}` | 同步刪除 S3 實體物件與資料庫中繼資料 |

### 大檔案分段上傳（`/api/v1/multipart-uploads`）

| Method | 路徑 | 用途 |
| :---: | :--- | :--- |
| `POST` | `/api/v1/multipart-uploads` | 初始化分段上傳並取得 `uploadId` |
| `GET` | `/api/v1/multipart-uploads/{uploadId}/parts/{partNumber}/presigned-url` | 簽發第 `1~10000` 片專片專用 PUT 預簽名網址 |
| `POST` | `/api/v1/multipart-uploads/{uploadId}/complete` | 依 `partNumber` 自動排序合併所有分片 |
| `DELETE` | `/api/v1/multipart-uploads/{uploadId}` | 中止分段上傳並釋放 S3 暫存分片 |

---

## 專案結構與技術細節

<details>
<summary><b>點擊展開：專案套件目錄樹（<code>com.example.module</code>）</b></summary>

```text
src/main/java/com/example/module
├── S3ModuleApplication.java               # Spring Boot 啟動入口
├── presentation/                          # 表現層（Inbound Adapters）
│   ├── controller/                        # FileStorageController, MultipartUploadController
│   ├── assembler/                         # FileStorageResourceAssembler（防腐轉換層）
│   ├── resource/in/ & resource/out/       # 純請求／回應載體（V+N+Resource / N+Ved+Resource）
│   └── advice/                            # GlobalExceptionHandler（400 / 404 / 502）
├── application/                           # 應用層（UseCases, Ports, CQRS Services）
│   ├── port/in/                           # Upload/Get/Delete/Clone/Presigned/Bind/Multipart UseCases
│   ├── port/out/                          # BlobStorageManagerPort, RepositoryPorts, ObjectKeyGeneratorPort
│   ├── service/                           # FileStorageCommandService, TwoPhaseFileUploadCommandService, FileStorageQueryService
│   ├── status/                            # FileLifecycleStatus（五態生命週期狀態機）
│   ├── command/ & query/ & dto/           # 純資料命令、查詢與結果載體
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

</details>

<details>
<summary><b>點擊展開：技術棧版本與跨 IDE 開發設定</b></summary>

### 技術棧
- **Java**: `21`（LTS，`maven-compiler-plugin` `<release>21</release>`）
- **Framework**: Spring Boot `4.2.0`（`webmvc`、`validation`、`data-jpa`、`h2console`）
- **Object Storage**: AWS SDK for Java v2（`software.amazon.awssdk:s3`，BOM `2.61.4`）
- **API Docs**: SpringDoc OpenAPI 3（`springdoc-openapi-starter-webmvc-ui:3.3.0`）
- **Build & Tooling**: Maven Wrapper（`3.9.16`）、Lombok（`annotationProcessorPaths`）、`.editorconfig`、`lombok.config`

### 跨 IDE 匯入說明
- **IntelliJ IDEA**：直接開啟 `pom.xml`，確認啟用 `Annotation Processors`。
- **VS Code**：安裝 *Extension Pack for Java* 後直接開啟資料夾即可編譯與測試。
- **Eclipse / STS**：`Import -> Existing Maven Projects`（若需即時補全請安裝 Lombok Agent）。

</details>

---

## 文件導覽地圖

### 新手入門與維運必讀
| 文件 | 說明 |
| :--- | :--- |
| [S3 協議技術說明](doc/s3-protocol.md) | 認識 S3 物件儲存核心概念、SigV4 簽章與標準 API |
| [手動建桶、CORS 與 Lifecycle 指南](doc/guide/bucket-setup-guide.md) | RustFS 與 MinIO 建桶、前端直傳 CORS 與 24h 暫存自動回收設定 |

### 架構與設計文件（`doc/architecture/`）
| 文件 | 說明 |
| :--- | :--- |
| [Port-Adapter 六角形架構設計](doc/architecture/port-adapter-design.md) | 分層邊界、Inbound/Outbound Ports、Adapter 封裝與跨雲設定表 |
| [CQRS 與輕量級 TCC / Saga 設計](doc/architecture/cqrs-and-saga-design.md) | 應用層讀寫分離、三段式短交易、原子 CAS、排程對帳與演進路線 |
| [持久化實體（Entity）設計](doc/architecture/entity-design.md) | 雙表 ER 圖、欄位字典、`@Version` 樂觀鎖、索引與 MySQL/PG 遷移注意 |
| [預簽名直傳與下載架構設計](doc/architecture/presigned-url-design.md) | 控制面／資料面分離（Valet Key）、離線簽章原理與四大上傳選型樹 |
| [兩段式檔案上傳模式分析](doc/architecture/two-phase-file-upload-analysis.md) | 雙桶隔離、三種失敗情境（A/B/C）拆解與實務強化評估 |
| [大檔案分段上傳機制與流程](doc/architecture/multipart-upload-design.md) | 分片切分規範、分片網址決定機制、ETag 排序與孤兒分片治理 |

### API 測試情境與實戰劇本（`doc/testing/`）
| 文件 | 說明 |
| :--- | :--- |
| **[00 - 測試總覽與測試前必做清單](doc/testing/00-api-test-scenarios.md)** | **動手測前先看這份**：建桶清單、啟動檢查與全部端點索引 |
| [01 - 單檔 CRUD 與管理測試](doc/testing/01-object-crud-scenarios.md) | 上傳、固定單桶上傳、下載／預覽、游標分頁、跨桶複製與刪除 |
| [02 - 預簽名直傳與下載測試](doc/testing/02-presigned-url-scenarios.md) | Happy Path 先行＋一鍵 PowerShell 腳本（`manual.pdf`） |
| [03 - 大檔案分段上傳測試](doc/testing/03-multipart-upload-scenarios.md) | Happy Path 先行＋Abort 流程＋異常速查表 |
| [03b - `CAR.psd`（25.83 MB）3 片實戰劇本](doc/testing/03b-multipart-upload-car-psd-scenarios.md) | 真實 Photoshop 檔切 3 片亂序合併與 SHA-256 驗收 |
| [04 - 端對端總驗收劇本（E2E / Smoke）](doc/testing/04-e2e-verification-scenarios.md) | 切換 MinIO / RustFS / AWS S3 時的 3 條核心閉環快速驗收 |
| [05 - 兩段式檔案上傳與綁定測試](doc/testing/05-two-phase-upload-scenarios.md) | Happy Path 先行＋雙桶搬遷、防越權、逾時對帳補償驗證 |
