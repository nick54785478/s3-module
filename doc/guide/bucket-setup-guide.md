# 手動建立 Bucket 操作指南（RustFS & MinIO）

本專案已於 `application-rustfs.yml` 與 `application-minio.yml` 中定義以下 Bucket 設定（均僅於 Application Service 層注入，不注入於 Infrastructure 層）：
- **預設／正式區 Bucket**：`s3.default-bucket` / `s3.formal-bucket` 預設皆為 **`s3-test-bucket`**。
- **兩段式上傳暫存區 Bucket**：`s3.temp-bucket` 預設為 **`s3-temp-bucket`**（僅於呼叫兩段式暫存預簽名與綁定 API 時需要）。

系統**不會自動建立 Bucket**，無論使用 `s3-test-bucket`、`s3-temp-bucket` 或其他自訂名稱，均須先由開發者於底層物件儲存服務中**手動建立**。若目標 Bucket 尚未建立，系統會回傳 `502 STORAGE_ERROR`（提示請先手動建立）。

> **重要提醒**：`docker-compose/rustfs/docker-compose.yml` 與 `docker-compose/minio/docker-compose.yml` 的 S3 API 皆綁定本機 `9000` Port，測試切換時同一時間僅需啟動其中一個容器。

---

## 1. S3 Bucket 命名規範（RustFS / MinIO / AWS S3 通用）

建立 Bucket 前請遵守標準 S3 命名規則，避免日後跨雲或相容性問題：
- 長度介於 **3 ~ 63 個字元**。
- 僅允許**小寫英文字母（`a-z`）、數字（`0-9`）與連字號（`-`）**。
- 必須以小寫字母或數字開頭及結尾。
- **禁止**使用大寫字母、底線（`_`）、空白或 IP 位址格式（例如 `192.168.1.1`）。
- 建議範例：`s3-module-dev`、`docs-bucket`、`media-uploads`。

---

## 2. RustFS 手動建立 Bucket（本專案預設）

對應設定檔：[docker-compose/rustfs/docker-compose.yml](../../docker-compose/rustfs/docker-compose.yml) 與 [application-rustfs.yml](../../src/main/resources/application-rustfs.yml)

### 2.1 啟動 RustFS 容器

```powershell
docker compose -f docker-compose/rustfs/docker-compose.yml up -d
```

啟動完成後服務端點：
- **S3 API**：`http://localhost:9000`
- **Web Console**：`http://localhost:9001`
- **登入帳號（Access Key）**：`rustfsadmin`
- **登入密碼（Secret Key）**：`rustfssecret123`

### 2.2 方式一：透過 RustFS Web Console 手動建立（推薦）

1. 開啟瀏覽器前往 `http://localhost:9001`。
2. 輸入帳號 `rustfsadmin` 與密碼 `rustfssecret123` 登入。
3. 於左側選單點選 **Buckets**，點擊右上角 **Create Bucket**（建立儲存桶）。
4. 輸入符合命名規範的 Bucket 名稱（例如 `s3-test-bucket`）。
5. 視需求選擇是否啟用：
   - **Versioning（版本控制）**：若需保留覆寫／刪除歷史版本可開啟，一般開發測試維持關閉即可。
   - **Object Lock**：除非有法遵不可竄改需求，維持關閉。
6. 點擊 **Create** 完成建立。
7. *(預設權限建議維持 **Private**)*：本專案透過 SigV4 **Presigned URL** 進行安全直傳與限時下載，無須將 Bucket 設為 Public。

### 2.3 方式二：透過 AWS CLI v2 建立（自動化／指令列）

```powershell
# PowerShell 設定暫時憑證並建立 Bucket
$env:AWS_ACCESS_KEY_ID = "rustfsadmin"
$env:AWS_SECRET_ACCESS_KEY = "rustfssecret123"
$env:AWS_DEFAULT_REGION = "us-east-1"

aws --endpoint-url http://localhost:9000 s3 mb s3://s3-test-bucket

# 驗證 Bucket 清單
aws --endpoint-url http://localhost:9000 s3 ls
```

### 2.4 若前端瀏覽器需透過 Presigned URL 直傳（CORS 設定）

當瀏覽器從不同 Origin（例如 `http://localhost:3000` 或 `http://localhost:5173`）直接 `PUT` 至 `http://localhost:9000` 時，請於 Bucket 設定 CORS（特別注意必須在 `ExposeHeaders` 暴露 **`ETag`**，分段上傳合併時前端才讀得到每片 ETag）：

```json
{
  "CORSRules": [
    {
      "AllowedOrigins": ["http://localhost:3000", "http://localhost:5173"],
      "AllowedMethods": ["GET", "PUT", "POST", "DELETE", "HEAD"],
      "AllowedHeaders": ["*"],
      "ExposeHeaders": ["ETag"],
      "MaxAgeSeconds": 3600
    }
  ]
}
```

可透過 AWS CLI 套用至指定 Bucket：
```powershell
aws --endpoint-url http://localhost:9000 s3api put-bucket-cors --bucket s3-test-bucket --cors-configuration file://cors.json
```

---

## 3. MinIO 手動建立 Bucket（備用／既有環境相容）

對應設定檔：[docker-compose/minio/docker-compose.yml](../../docker-compose/minio/docker-compose.yml) 與 [application-minio.yml](../../src/main/resources/application-minio.yml)

### 3.1 啟動 MinIO 容器

> 若先前已啟動 RustFS，請先停止以避免 `9000` Port 衝突：`docker compose -f docker-compose/rustfs/docker-compose.yml down`

```powershell
docker compose -f docker-compose/minio/docker-compose.yml up -d
```

啟動完成後服務端點：
- **S3 API**：`http://localhost:9000`
- **Web Console**：`http://localhost:9090`
- **Root 帳號**：`admin`
- **Root 密碼**：`admin123`

### 3.2 方式一：透過 MinIO Web Console 手動建立（推薦）

1. 開啟瀏覽器前往 `http://localhost:9090`。
2. 使用帳號 `admin` 與密碼 `admin123` 登入。
3. 於左側選單點選 **Administrator → Buckets**（或直接點選 **Buckets**），按下右上角 **Create Bucket**。
4. 輸入 Bucket 名稱（例如 `s3-test-bucket`），依需求勾選 Versioning / Quota（一般開發維持預設即可）。
5. 點擊 **Create Bucket** 完成建立。
6. *(進階安全建議)*：正式環境可至左側 **Access Keys → Create access key** 建立專屬應用的 Access Key / Secret Key，並套用僅限特定 Bucket 的最小權限 Policy，取代 Root 帳密填入環境變數 `S3_ACCESS_KEY` / `S3_SECRET_KEY`。

### 3.3 方式二：透過 MinIO Client (`mc`) 或 AWS CLI 建立

**使用 `mc`（MinIO 官方 CLI，亦可直接於容器內執行）**：
```powershell
docker exec -it minio-container-name mc alias set local-minio http://localhost:9000 admin admin123
docker exec -it minio-container-name mc mb local-minio/s3-test-bucket
docker exec -it minio-container-name mc ls local-minio
```

**或使用本機 AWS CLI v2**：
```powershell
$env:AWS_ACCESS_KEY_ID = "admin"
$env:AWS_SECRET_ACCESS_KEY = "admin123"
$env:AWS_DEFAULT_REGION = "us-east-1"

aws --endpoint-url http://localhost:9000 s3 mb s3://s3-test-bucket
aws --endpoint-url http://localhost:9000 s3 ls
```

---

## 4. 啟動應用程式並驗證自訂 Bucket

1. 確認 [application.yml](../../src/main/resources/application.yml) 的 `spring.profiles.active`（預設 `rustfs`，切換 MinIO 改為 `minio` 或設環境變數 `S3_PROVIDER=minio`）。
2. 啟動 Spring Boot 服務：
   ```powershell
   .\mvnw.cmd spring-boot:run
   ```
3. 開啟 Swagger UI `http://localhost:8080/swagger-ui.html`，或執行 `curl` 驗證上傳至手動建立的 `s3-test-bucket`：
   ```bash
   # 1. 上傳檔案（bucket 為必填）
   curl -X POST "http://localhost:8080/api/v1/files?bucket=s3-test-bucket&tenantId=dev" \
     -F "file=@README.md;type=text/markdown"

   # 2. 分頁列舉該 Bucket 內物件（bucket 為必填）
   curl "http://localhost:8080/api/v1/files?bucket=s3-test-bucket&maxKeys=10"
   ```
4. 若傳入尚未建立的 Bucket（例如 `bucket=not-created-yet`），API 會明確回傳 `502 Bad Gateway`：
   ```json
   {
     "code": "STORAGE_ERROR",
     "message": "目標 Bucket 不存在，請先於物件儲存服務手動建立: not-created-yet",
     "timestamp": "2026-12-25T02:40:00"
   }
   ```

---

## 5. 兩段式上傳暫存區（`s3-temp-bucket`）與 Lifecycle Policy 設定

若使用兩段式上傳 API（`POST /api/v1/files/staging/presigned-upload` → `POST /api/v1/files/{fileId}/bind`），請同時手動建立 **`s3-temp-bucket`** 並為其設定 **Lifecycle Policy**，讓棄單暫存檔與中斷的分片碎片於 24 小時後由儲存引擎自動回收：

### 5.1 建立 `s3-temp-bucket`

```powershell
# RustFS 或 MinIO（請先設定對應 AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY）
aws --endpoint-url http://localhost:9000 s3 mb s3://s3-temp-bucket
```

### 5.2 套用 24 小時自動回收 Lifecycle Policy（`lifecycle-temp.json`）

```json
{
  "Rules": [
    {
      "ID": "expire-staging-objects-and-incomplete-multipart-24h",
      "Status": "Enabled",
      "Filter": {},
      "Expiration": {
        "Days": 1
      },
      "AbortIncompleteMultipartUpload": {
        "DaysAfterInitiation": 1
      }
    }
  ]
}
```

透過 AWS CLI 套用規則至 `s3-temp-bucket`：
```powershell
aws --endpoint-url http://localhost:9000 s3api put-bucket-lifecycle-configuration `
  --bucket s3-temp-bucket `
  --lifecycle-configuration file://lifecycle-temp.json
```
