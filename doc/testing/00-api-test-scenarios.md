# S3 Module REST API 測試情境總覽

本文件為 `FileStorageController`（`/api/v1/files`）與 `MultipartUploadController`（`/api/v1/multipart-uploads`）之測試情境主索引。為方便閱讀與逐項驗證，完整 **Request Data（HTTP 請求／Body 範例）與預期結果（Status／Header／JSON／資料庫與 S3 狀態）** 已依功能模組拆分為五份分冊文件。

---

## 1. 測試前必做準備（Pre-Test Checklist）

執行本目錄下任何手動 API 測試或端對端劇本前，請依序完成以下 **5 項前置作業**：

### Step 1：啟動 S3 物件儲存服務並對齊 Spring Profile

> **注意**：RustFS 與 MinIO 容器的 S3 API 皆佔用本機 `9000` Port，**同一時間只能啟動其中一個**；且 [application.yml](../../src/main/resources/application.yml) 的 `spring.profiles.active` 必須與實際啟動的容器一致，否則會發生 `403 Forbidden`。

| 儲存後端 | 啟動指令 | Profile（`application.yml`） | Web Console | 帳號 / 密碼 |
| :--- | :--- | :--- | :--- | :--- |
| **RustFS** | `docker compose -f docker-compose/rustfs/docker-compose.yml up -d` | `rustfs`（`S3_PROVIDER=rustfs`） | `http://localhost:9001` | `rustfsadmin` / `rustfssecret123` |
| **MinIO** | `docker compose -f docker-compose/minio/docker-compose.yml up -d` | `minio`（`S3_PROVIDER=minio`） | `http://localhost:9090` | `admin` / `admin123` |

### Step 2：手動建立測試所需 Bucket（本系統不會自動建桶）

所有操作都會先檢核目標 Bucket 是否存在，未建桶會直接回傳 `502 STORAGE_ERROR`。請依欲測試的分冊範圍手動建立以下 Bucket（詳細 UI／CLI 步驟見 [bucket-setup-guide.md](../guide/bucket-setup-guide.md)）：

| Bucket 名稱 | 必建程度 | 對應設定／用途 | 涵蓋測試分冊與案例 |
| :--- | :---: | :--- | :--- |
| **`s3-test-bucket`** | **必建** | `s3.default-bucket` / `s3.formal-bucket`（預設與正式區主測試桶） | 分冊一～五全數核心案例 |
| **`s3-temp-bucket`** | **必建（測兩段式時）** | `s3.temp-bucket`（兩段式上傳暫存區隔離桶） | 分冊五（`TC-2P-01` ~ `TC-2P-14`） |
| **`s3-clone-bucket`** | 選建 | 跨 Bucket 複製目標桶 | 分冊一（`TC-OBJ-27`） |
| **`s3-formal-archive`** | 選建 | 兩段式綁定指定自訂正式桶／異桶重綁拒絕 | 分冊五（`TC-2P-07`、`TC-2P-08`） |
| `not-created-bucket` | **請勿建立** | 保留作為「Bucket 未建立回傳 502」之負向測試 | 分冊一（`TC-OBJ-04`） |

**PowerShell 一鍵建立全部測試 Bucket（AWS CLI v2）**：
```powershell
# 1. 依實際啟動的容器選擇對應帳密（二選一）：
# 若為 RustFS：
$env:AWS_ACCESS_KEY_ID = "rustfsadmin"; $env:AWS_SECRET_ACCESS_KEY = "rustfssecret123"
# 若為 MinIO：
# $env:AWS_ACCESS_KEY_ID = "admin"; $env:AWS_SECRET_ACCESS_KEY = "admin123"
$env:AWS_DEFAULT_REGION = "us-east-1"

# 2. 建立必建與選建測試 Bucket
aws --endpoint-url http://localhost:9000 s3 mb s3://s3-test-bucket
aws --endpoint-url http://localhost:9000 s3 mb s3://s3-temp-bucket
aws --endpoint-url http://localhost:9000 s3 mb s3://s3-clone-bucket
aws --endpoint-url http://localhost:9000 s3 mb s3://s3-formal-archive

# 3. 驗證建立結果
aws --endpoint-url http://localhost:9000 s3 ls
```

### Step 3：選配儲存桶規則（Lifecycle Policy 與 CORS）

- **兩段式暫存檔自動回收（分冊五 `TC-2P-14`）**：建議對 `s3-temp-bucket` 套用 24 小時 `Expiration` ＋ `AbortIncompleteMultipartUpload` Lifecycle Policy（設定檔範例見 [bucket-setup-guide.md 第 5 節](../guide/bucket-setup-guide.md#5-兩段式上傳暫存區s3-temp-bucket與-lifecycle-policy-設定)）。
- **瀏覽器前端直傳（分冊二、三、五）**：若由瀏覽器跨來源直接 `PUT` 至 `http://localhost:9000`，請於 `s3-test-bucket` 與 `s3-temp-bucket` 設定 CORS 並務必在 `ExposeHeaders` 暴露 **`ETag`**。

### Step 4：啟動 `s3-module` 應用程式並確認端點

```powershell
.\mvnw.cmd spring-boot:run
```
- **檢查啟動日誌**：確認 `S3ClientConfig` 輸出的 `endpoint`、`accessKey`、`pathStyleAccess` 與 Step 1 啟動的容器完全吻合。
- **服務位址**：`http://localhost:8080`
- **Swagger UI**：`http://localhost:8080/swagger-ui.html`
- **OpenAPI JSON**：`http://localhost:8080/v3/api-docs`
- **H2 Console**：`http://localhost:8080/h2-console`（JDBC URL：`jdbc:h2:mem:s3db`、User Name：`sa`、Password：留空；資料表：`s3_object_metadata`、`s3_multipart_upload_session`）

### Step 5：準備測試用範例檔案（視分冊需求）

- **本專案內建測試範例檔目錄（`doc/testing/testdoc/`）**：
  - [testdoc/manual.pdf](testdoc/manual.pdf)：分冊二預簽名直傳測試檔（`TC-OBJ-14` / `TC-OBJ-18`）。
  - [testdoc/秘密 報告(v1).pdf](testdoc/秘密%20報告(v1).pdf)：中文與特殊字元檔名測試檔（`TC-OBJ-03` 等）。
  - [testdoc/兩段式檔案上傳模式.docx](testdoc/兩段式檔案上傳模式.docx)：Office 文件測試檔。
- **其他補充測試檔**：
  - 一般單檔／文字預覽（分冊一、二、五）：可另備小文字檔（如 `report.md`、`notes.txt`、`中文說明.md`）與 0 位元組空檔（`empty.txt`，供 `TC-OBJ-04` 驗證）。
  - **大檔案分段上傳測試（分冊三、四）**：S3 協議要求非最後一片單片須 **≥ 5 MB**，建議預先切分 `6 MB + 6 MB` 共 `12 MB` 的兩片測試檔（產生指令見 [04-e2e-verification-scenarios.md](04-e2e-verification-scenarios.md#tc-e2e-03大檔案分段上傳完整閉環12-mb-兩片切分)）。

---

## 2. 標準錯誤回應格式（`ErrorOccurredResource`）

| HTTP 狀態碼 | `code` | 說明 |
| :--- | :--- | :--- |
| `400 Bad Request` | `INVALID_REQUEST` | `@Valid` 請求欄位檢核失敗、租戶歸屬不符（IDOR）或參數不合法 |
| `404 Not Found` | `FILE_NOT_FOUND` | 查無指定 `fileId` 或 `uploadId` |
| `502 Bad Gateway` | `STORAGE_ERROR` | 底層 S3 操作異常、Bucket 尚未手動建立、空檔、參數邊界錯誤或工作階段／生命週期狀態不合法 |

```json
{
  "code": "FILE_NOT_FOUND",
  "message": "找不到指定的檔案中繼資料: missing-id",
  "timestamp": "2026-12-25T12:00:00"
}
```

---

## 3. 測試情境分冊索引

| 分冊文件 | 涵蓋端點與範圍 | 測試案例數 |
| :--- | :--- | :---: |
| [01-object-crud-scenarios.md](01-object-crud-scenarios.md) | 單檔上傳、查詢中繼資料、串流下載／預覽、游標分頁列舉、複製與刪除（`TC-OBJ-01` ~ `TC-OBJ-13`, `TC-OBJ-26` ~ `TC-OBJ-30`） | 18 |
| [02-presigned-url-scenarios.md](02-presigned-url-scenarios.md) | 預簽名 PUT 上傳、確認直傳完成、預簽名 GET 預覽／下載（`TC-OBJ-14` ~ `TC-OBJ-25`） | 12 |
| [03-multipart-upload-scenarios.md](03-multipart-upload-scenarios.md) | 大檔案分段初始化、分片預簽名、亂序 ETag 合併與中止清理（`TC-MPU-01` ~ `TC-MPU-15`） | 15 |
| [03b-multipart-upload-car-psd-scenarios.md](03b-multipart-upload-car-psd-scenarios.md) | `CAR.psd`（25.83 MB）3 片切分分段上傳實戰範例與 SHA-256 驗收（`TC-CAR-01` ~ `TC-CAR-09`） | 9 |
| [04-e2e-verification-scenarios.md](04-e2e-verification-scenarios.md) | 搭配真實 RustFS／MinIO／AWS S3 之端對端 `curl` 與 H2 SQL 驗收劇本（`TC-E2E-01` ~ `TC-E2E-03`） | 3 |
| [05-two-phase-upload-scenarios.md](05-two-phase-upload-scenarios.md) | 兩段式檔案上傳（暫存區預簽名、跨桶搬遷綁定、冪等／IDOR 防護、失敗重試與逾時對帳補償，`TC-2P-01` ~ `TC-2P-14`） | 14 |

---

## 4. 端點與案例快速對照矩陣

| 控制器 | HTTP 端點 | 案例編號 | 所在分冊 |
| :--- | :--- | :--- | :--- |
| `FileStorageController` | `POST /api/v1/files` | `TC-OBJ-01`, `TC-OBJ-03` ~ `TC-OBJ-04` | [分冊一](01-object-crud-scenarios.md#1-單檔直接上傳post-apiv1files) |
| `FileStorageController` | `POST /api/v1/files/default` | `TC-OBJ-02` | [分冊一](01-object-crud-scenarios.md#tc-obj-02單桶微服務專用上傳-apipost-apiv1filesdefault固定-bucket-並支援傳入參數) |
| `FileStorageController` | `GET /api/v1/files/{fileId}` | `TC-OBJ-05` ~ `TC-OBJ-06` | [分冊一](01-object-crud-scenarios.md#2-查詢檔案中繼資料get-apiv1filesfileid) |
| `FileStorageController` | `GET /api/v1/files/{fileId}/content` | `TC-OBJ-07` ~ `TC-OBJ-10` | [分冊一](01-object-crud-scenarios.md#3-串流下載或預覽檔案內容get-apiv1filesfileidcontent) |
| `FileStorageController` | `GET /api/v1/files` | `TC-OBJ-11` ~ `TC-OBJ-13` | [分冊一](01-object-crud-scenarios.md#4-分頁列舉檔案鍵值get-apiv1files) |
| `FileStorageController` | `POST /api/v1/files/presigned-upload` | `TC-OBJ-14` ~ `TC-OBJ-17` | [分冊二](02-presigned-url-scenarios.md#step-1向後端申請預簽名上傳網址tc-obj-14) |
| `FileStorageController` | `POST /api/v1/files/{fileId}/confirm` | `TC-OBJ-18` ~ `TC-OBJ-21` | [分冊二](02-presigned-url-scenarios.md#step-3通知後端確認上傳完成tc-obj-18-下半) |
| `FileStorageController` | `POST /api/v1/files/staging/presigned-upload` | `TC-2P-01` ~ `TC-2P-04` | [分冊五](05-two-phase-upload-scenarios.md#1-階段一申請暫存區預簽名上傳網址post-apiv1filesstagingpresigned-upload) |
| `FileStorageController` | `POST /api/v1/files/{fileId}/bind` | `TC-2P-05` ~ `TC-2P-14` | [分冊五](05-two-phase-upload-scenarios.md#2-階段二正式綁定與跨桶搬遷post-apiv1filesfileidbind) |
| `FileStorageController` | `GET /api/v1/files/{fileId}/presigned-url` | `TC-OBJ-22` ~ `TC-OBJ-25` | [分冊二](02-presigned-url-scenarios.md#step-4取得預簽名預覽或下載連結tc-obj-22--tc-obj-23) |
| `FileStorageController` | `POST /api/v1/files/{fileId}/clone` | `TC-OBJ-26` ~ `TC-OBJ-28` | [分冊一](01-object-crud-scenarios.md#5-複製檔案post-apiv1filesfileidclone) |
| `FileStorageController` | `DELETE /api/v1/files/{fileId}` | `TC-OBJ-29` ~ `TC-OBJ-30` | [分冊一](01-object-crud-scenarios.md#6-刪除檔案delete-apiv1filesfileid) |
| `MultipartUploadController` | `POST /api/v1/multipart-uploads` | `TC-MPU-01` ~ `TC-MPU-03` | [分冊三](03-multipart-upload-scenarios.md#step-1初始化分段上傳tc-mpu-01) |
| `MultipartUploadController` | `GET /api/v1/multipart-uploads/{uploadId}/parts/{partNumber}/presigned-url` | `TC-MPU-04` ~ `TC-MPU-07` | [分冊三](03-multipart-upload-scenarios.md#step-2簽發各分片預簽名上傳網址tc-mpu-04) |
| `MultipartUploadController` | `POST /api/v1/multipart-uploads/{uploadId}/complete` | `TC-MPU-08` ~ `TC-MPU-12` | [分冊三](03-multipart-upload-scenarios.md#step-4提交所有分片-etag-完成合併tc-mpu-08) |
| `MultipartUploadController` | `DELETE /api/v1/multipart-uploads/{uploadId}` | `TC-MPU-13` ~ `TC-MPU-15` | [分冊三](03-multipart-upload-scenarios.md#二主動中止分段上傳流程abort-pathtc-mpu-13) |

---

## 5. 現有自動化測試覆蓋對照

| 測試層級 | 對應測試類別 | 已驗證重點 |
| :--- | :--- | :--- |
| WebMVC 切片測試 | `FileStorageControllerTest` | 上傳、下載中文 Header、404、400 欄位檢核、分頁、分段上傳四階段端點、兩段式暫存預簽名與正式綁定端點 |
| OpenAPI 整合測試 | `OpenApiDocumentationIntegrationTest` | `/v3/api-docs` 端點與 API 規格輸出 |
| Application UseCase 測試 | `FileStorageCommandServiceTest`、`FileStorageQueryServiceTest`、`TwoPhaseFileUploadCommandServiceTest` | 全部 Command／Query／兩段式綁定 UseCase 正向流程、狀態機阻擋、CAS 併發與逾時對帳補償 |
| Infrastructure S3 測試 | `S3BlobStorageManagerAdapterTest`、`ObjectKeyHelperTest` | S3 SDK 操作、404 vs 403 分類、UTF-8 預覽 Header、千筆批次刪除、分段排序、路徑穿越消毒 |
| H2 持久化整合測試 | `PersistenceRepositoryAdapterIntegrationTest` | `s3_object_metadata` 與 `s3_multipart_upload_session` 真實 H2 讀寫、兩段式 CAS 狀態轉換與逾時查詢 |
