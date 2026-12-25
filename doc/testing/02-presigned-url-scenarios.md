# 分冊二：預簽名直傳、確認與預覽下載測試情境（`FileStorageController`）

> **所屬端點**：`POST /api/v1/files/presigned-upload`、`POST /api/v1/files/{fileId}/confirm`、`GET /api/v1/files/{fileId}/presigned-url`  
> **架構設計說明**：[presigned-url-design.md](../architecture/presigned-url-design.md)（控制面與資料面分離、SigV4 簽章與四大上傳模式選型）  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)（必建 `s3-test-bucket`；測試檔：[testdoc/manual.pdf](testdoc/manual.pdf)）  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 流程總覽（先看懂這張表再動手）

預簽名模式（Valet Key Pattern）共有 **4 個步驟**，請特別留意 **Step 2 與 Step 4 開啟連結時都不會經過本系統（`localhost:8080`）**：

| 步驟 | 呼叫對象 | 動作 | 關鍵輸入 | 關鍵產出（給下一步用） | 測試工具 |
| :---: | :--- | :--- | :--- | :--- | :--- |
| **Step 1** | 本系統 `:8080` | `POST /api/v1/files/presigned-upload` | 檔名 `manual.pdf` | **`fileId`** + **`putUrl`**（DB = `PENDING_UPLOAD`） | Swagger UI / Postman |
| **Step 2** | **S3 / MinIO `:9000`** *(不經後端)* | `PUT {putUrl}` | 本機檔案 `manual.pdf` | S3 回 `200 OK` + `ETag`（檔案寫入 S3） | PowerShell / Postman / `curl` |
| **Step 3** | 本系統 `:8080` | `POST /api/v1/files/{fileId}/confirm` | Step 1 的 **`fileId`** | DB 狀態由 `PENDING_UPLOAD` → **`ACTIVE`** | Swagger UI / Postman |
| **Step 4** | 本系統 `:8080` → 瀏覽器直開 `:9000` | `GET /api/v1/files/{fileId}/presigned-url` | Step 1 的 **`fileId`** | **`getUrl`**（貼到瀏覽器新分頁預覽／下載） | Swagger UI + 瀏覽器 |

---

## 一、Happy Path 主流程（照 Step 1 → 4 順序一次跑完）

### Step 1：向後端申請預簽名上傳網址（`TC-OBJ-14`）

- **目的**：向本系統預約上傳位置，取得有時效性的 `putUrl` 與唯一 `fileId`（此時 S3 上**還沒有檔案**）。
- **Request Data**（於 Swagger UI 或 Postman 呼叫本系統 `localhost:8080`）：
  ```http
  POST /api/v1/files/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "bucket": "s3-test-bucket",
    "originalFileName": "manual.pdf",
    "contentType": "application/pdf",
    "expiryMinutes": 10
  }
  ```
- **預期結果（`201 Created`）**：
  ```json
  {
    "fileId": "<系統現場產生的隨機 UUID，以下記為 {fileId}>",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_manual.pdf",
    "url": "http://localhost:9000/s3-test-bucket/tenant-a/2026/12/25/{fileId}_manual.pdf?X-Amz-Algorithm=AWS4-HMAC-SHA256&...&X-Amz-Expires=600&X-Amz-Signature=<64-hex>",
    "expiryMinutes": 10
  }
  ```
- **檢查點**：
  - 記下回傳的 **`fileId`**（給 Step 3、4 用）與 **`url`**（記為 `{putUrl}`，給 Step 2 用，**有效時間 10 分鐘，請立即執行 Step 2**）。
  - H2 `s3_object_metadata` 新增 1 筆紀錄：`status = 'PENDING_UPLOAD'`、`content_length = NULL`。

---

### Step 2：直傳本機檔案至 S3 預簽名網址（`TC-OBJ-18` 上半）

> [!IMPORTANT]
> **這一步不經過本系統（`localhost:8080`）！**  
> Swagger UI 上不會有這支 `PUT` API。請直接用 **PowerShell、Postman 或 `curl`**，把本機檔案 `doc/testing/testdoc/manual.pdf` 送到 Step 1 回傳的 `{putUrl}`（直連 `localhost:9000`）。

任選以下一種工具執行即可：

- **方式 A：PowerShell（推薦，於專案根目錄執行）**
  ```powershell
  $putUrl = "<貼上 Step 1 回傳的 url>"
  $filePath = ".\doc\testing\testdoc\manual.pdf"
  Invoke-WebRequest -Method Put -Uri $putUrl -InFile $filePath -ContentType "application/pdf"
  ```
- **方式 B：`curl`（於專案根目錄執行）**
  ```bash
  curl -i -X PUT --upload-file "./doc/testing/testdoc/manual.pdf" -H "Content-Type: application/pdf" "<貼上 Step 1 回傳的 url>"
  ```
- **方式 C：Postman**
  1. 網址列左邊的 HTTP 方法下拉選單改選 **`PUT`**，將 Step 1 回傳的 `url` 原封不動貼上（**不要改任何 Query 參數**）。
  2. **Auth 分頁**維持 **`No Auth`**（不要手動加帳密或 Token，否則驗簽會失敗回 `403`）。
  3. **Body 分頁**勾選 **`binary`**（不要選 `form-data`），按 `Select File` 挑選 `doc/testing/testdoc/manual.pdf` 後按 **Send**。

- **預期結果（MinIO / RustFS 直接回應）**：
  - **HTTP Status**：`200 OK`
  - **Response Headers**：含 `ETag: "<32-hex-md5>"`，Response Body 為空。
  - 若出現 `Request has expired` 代表超過 10 分鐘時效，重跑 Step 1 拿新 `url` 即可。

---

### Step 3：通知後端確認上傳完成（`TC-OBJ-18` 下半）

- **目的**：通知本系統檢查 S3 確實已收到檔案，並將中繼資料轉為正式可用（`ACTIVE`）。
- **Request Data**（**請將 `{fileId}` 替換為 Step 1 實際收到的 UUID**）：
  ```http
  POST /api/v1/files/{fileId}/confirm HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "contentLength": 204800
  }
  ```
  > `contentLength` 為選填，可填實際檔案位元組長度（PowerShell 查詢：`(Get-Item .\doc\testing\testdoc\manual.pdf).Length`）。
- **預期結果（`200 OK`）**：
  ```json
  {
    "fileId": "{fileId}",
    "tenantId": "tenant-a",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_manual.pdf",
    "originalFileName": "manual.pdf",
    "contentType": "application/pdf",
    "contentLength": 204800,
    "status": "ACTIVE",
    "createdAt": "2026-12-25T16:00:00",
    "updatedAt": "2026-12-25T16:01:00"
  }
  ```
- **檢查點**：H2 `s3_object_metadata` 該筆紀錄由 `PENDING_UPLOAD` 更新為 **`ACTIVE`**。

---

### Step 4：取得預簽名預覽或下載連結（`TC-OBJ-22` / `TC-OBJ-23`）

#### 4-A. 瀏覽器內預覽模式（`TC-OBJ-22`，`download=false`）
- **Request Data**：
  ```http
  GET /api/v1/files/{fileId}/presigned-url?download=false&expiryMinutes=10 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果（`200 OK`）**：
  ```json
  {
    "fileId": "{fileId}",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_manual.pdf",
    "url": "http://localhost:9000/s3-test-bucket/...?response-content-disposition=inline%3B%20filename%2A%3DUTF-8%27%27manual.pdf&response-content-type=application%2Fpdf&...&X-Amz-Expires=600&X-Amz-Signature=<64-hex>",
    "expiryMinutes": 10
  }
  ```
- **驗證方式**：複製回傳的 `url` **直接貼到瀏覽器新分頁網址列**開啟，即會在瀏覽器內直接預覽 PDF（若檔名為 `.md` / `.txt` 則自動補上 `charset=utf-8` 防止中文亂碼）。

#### 4-B. 強制下載模式（`TC-OBJ-23`，`download=true`）
- **Request Data**：
  ```http
  GET /api/v1/files/{fileId}/presigned-url?download=true&expiryMinutes=5 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果（`200 OK`）**：回傳的 `url` 包含 `response-content-disposition=attachment` 且**不包含** `response-content-type=`；貼到瀏覽器新分頁即會觸發檔案下載。

---

### 一鍵跑完 Happy Path（PowerShell 完整腳本）

不想手動複製貼上 `fileId` 與 `url` 時，可直接於專案根目錄執行以下腳本，30 秒內自動串完 Step 1 → Step 4：

```powershell
$filePath = ".\doc\testing\testdoc\manual.pdf"
$fileSize = (Get-Item $filePath).Length

# Step 1：向後端申請預簽名 PUT 網址
$step1 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/presigned-upload" `
  -ContentType "application/json" `
  -Body '{"tenantId":"tenant-a","bucket":"s3-test-bucket","originalFileName":"manual.pdf","contentType":"application/pdf","expiryMinutes":10}'
Write-Host "Step 1 OK -> fileId = $($step1.fileId)"

# Step 2：直接 PUT 檔案至 S3（不經過後端）
$putResp = Invoke-WebRequest -Method Put -Uri $step1.url -InFile $filePath -ContentType "application/pdf"
Write-Host "Step 2 OK -> S3 Status = $($putResp.StatusCode), ETag = $($putResp.Headers['ETag'])"

# Step 3：通知後端確認上傳完成
$confirmBody = @{ contentLength = $fileSize } | ConvertTo-Json
$step3 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/$($step1.fileId)/confirm" `
  -ContentType "application/json" `
  -Body $confirmBody
Write-Host "Step 3 OK -> DB status = $($step3.status), contentLength = $($step3.contentLength)"

# Step 4：申請預簽名預覽連結（可複製印出的網址貼到瀏覽器新分頁開啟）
$step4 = Invoke-RestMethod -Method Get `
  -Uri "http://localhost:8080/api/v1/files/$($step1.fileId)/presigned-url?download=false&expiryMinutes=10"
Write-Host "Step 4 OK -> 預覽網址：$($step4.url)"
```

---

## 二、選填參數與預設值變體（Variant Cases）

### `TC-OBJ-15`：申請預簽名上傳時僅填必填 `originalFileName`（套用所有預設值）

- **Request Data**：
  ```http
  POST /api/v1/files/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "originalFileName": "photo.png"
  }
  ```
- **預期結果（`201 Created`）**：`bucket` 自動套用 `s3-test-bucket`、`tenantId` 套用 `default`、`expiryMinutes` 套用 `15`（`X-Amz-Expires=900`）。

---

### `TC-OBJ-19`：呼叫 `/confirm` 時省略 Request Body

- **Request Data**：
  ```http
  POST /api/v1/files/{fileId}/confirm HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果（`200 OK`）**：回傳 `FileRetrievedResource`，`status` 更新為 `"ACTIVE"`，`contentLength` 保留原值（未曾提供則為 `null`）。

---

## 三、異常與邊界驗證（Error / Negative Cases）

| 案例編號 | 端點與異常輸入 | 預期 HTTP Status | 預期錯誤代碼（`code`） | 預期錯誤訊息重點 |
| :--- | :--- | :---: | :--- | :--- |
| **`TC-OBJ-16`** | `POST /api/v1/files/presigned-upload`<br>`{"originalFileName": "   "}` | `400 Bad Request` | `INVALID_REQUEST` | `originalFileName: originalFileName 不可為空` |
| **`TC-OBJ-17`** | `POST /api/v1/files/presigned-upload`<br>`{"originalFileName": "manual.pdf", "expiryMinutes": 1441}`（或 `0`） | `400 Bad Request` | `INVALID_REQUEST` | `expiryMinutes: expiryMinutes 不可超過 1440 分鐘`（有效範圍 1 ~ 1440） |
| **`TC-OBJ-20`** | `POST /api/v1/files/{fileId}/confirm`<br>執行完 Step 1 但**跳過 Step 2 未上傳至 S3** 即呼叫確認 | `502 Bad Gateway` | `STORAGE_ERROR` | `S3 儲存體尚未找到對應上傳檔案: ...`（DB 維持 `PENDING_UPLOAD`） |
| **`TC-OBJ-21A`** | `POST /api/v1/files/{fileId}/confirm`<br>`{"contentLength": -1}` | `400 Bad Request` | `INVALID_REQUEST` | `contentLength: contentLength 不可小於 0` |
| **`TC-OBJ-21B`** | `POST /api/v1/files/missing-file/confirm` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的檔案中繼資料: missing-file` |
| **`TC-OBJ-24`** | `GET /api/v1/files/missing-id/presigned-url` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的檔案中繼資料: missing-id` |
| **`TC-OBJ-25`** | `GET /api/v1/files/{fileId}/presigned-url?expiryMinutes=0` | `502 Bad Gateway` | `STORAGE_ERROR` | `預簽名有效分鐘數 expiryMinutes 必須大於 0` |
