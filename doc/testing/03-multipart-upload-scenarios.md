# 分冊三：大檔案分段上傳 API 測試情境（`MultipartUploadController`）

> **所屬端點**：`POST /api/v1/multipart-uploads`、`GET /api/v1/multipart-uploads/{uploadId}/parts/{partNumber}/presigned-url`、`POST /api/v1/multipart-uploads/{uploadId}/complete`、`DELETE /api/v1/multipart-uploads/{uploadId}`  
> **實戰檔案劇本**：[03b-multipart-upload-car-psd-scenarios.md](03b-multipart-upload-car-psd-scenarios.md)（使用 `doc/testing/testData/CAR.psd` 25.83 MB 實測 3 片上傳與 SHA-256 比對）  
> **架構設計說明**：[multipart-upload-design.md](../architecture/multipart-upload-design.md)（分片切分規則、ETag 排序與孤兒分片清理）  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)（必建 `s3-test-bucket`；若由瀏覽器直傳請設定 CORS 並暴露 `ETag`）  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 流程總覽（先看懂這張表再動手）

分段上傳（Multipart Upload）的 Happy Path 共有 **4 個 API／傳輸步驟**，**Step 3 的分片直傳同樣不經過本系統（`localhost:8080`）**：

| 步驟 | 呼叫對象 | 動作 | 關鍵輸入 | 關鍵產出（給下一步用） | 測試工具 |
| :---: | :--- | :--- | :--- | :--- | :--- |
| **Step 1** | 本系統 `:8080` | `POST /api/v1/multipart-uploads` | 檔名 `backup-2026.tar.gz` | **`uploadId`** + **`fileId`**（雙表 `INITIATED` / `PENDING_UPLOAD`） | Swagger UI / Postman |
| **Step 2** | 本系統 `:8080` | `GET .../parts/{1,2}/presigned-url` | Step 1 的 **`uploadId`** | **`part1Url`**、**`part2Url`** | Swagger UI / Postman |
| **Step 3** | **S3 / MinIO `:9000`** *(不經後端)* | `PUT {part1Url}`、`PUT {part2Url}` | 兩片 ≥ 5 MB 分片檔 | 每片回應 Header 的 **`ETag_1`**、**`ETag_2`** | PowerShell / Postman / `curl` |
| **Step 4** | 本系統 `:8080` | `POST .../{uploadId}/complete` | **`uploadId`** + **`partETags`** | S3 合併完成（雙表轉 **`COMPLETED` / `ACTIVE`**） | Swagger UI / Postman |

---

## 一、Happy Path 主流程（照 Step 0 → 4 順序一次跑完）

### Step 0：準備兩片測試分片檔（S3 規定非最後一片須 ≥ 5 MB）

在專案根目錄執行以下 PowerShell，產生兩片各 6 MB 的測試檔（共 12 MB）：

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$b1 = New-Object byte[] (6MB); $rng.GetBytes($b1); [IO.File]::WriteAllBytes(".\part1.bin", $b1)
$b2 = New-Object byte[] (6MB); $rng.GetBytes($b2); [IO.File]::WriteAllBytes(".\part2.bin", $b2)
```

---

### Step 1：初始化分段上傳（`TC-MPU-01`）

- **目的**：請後端向 S3 申請一組新的 `uploadId`，並建立工作階段紀錄。
- **Request Data**（呼叫本系統 `localhost:8080`）：
  ```http
  POST /api/v1/multipart-uploads HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "bucket": "s3-test-bucket",
    "originalFileName": "backup-2026.tar.gz",
    "contentType": "application/gzip"
  }
  ```
- **預期結果（`201 Created`）**：
  ```json
  {
    "uploadId": "<系統回傳的 S3 UploadId，以下記為 {uploadId}>",
    "fileId": "<系統現場產生的 UUID，以下記為 {fileId}>",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_backup-2026.tar.gz",
    "originalFileName": "backup-2026.tar.gz",
    "status": "INITIATED",
    "createdAt": "2026-12-25T17:00:00"
  }
  ```
- **檢查點**：
  - 記下回傳的 **`uploadId`**（給 Step 2、4 用）與 **`fileId`**（合併完成後查詢／下載用）。
  - H2 雙表：`s3_multipart_upload_session.status = 'INITIATED'`、`s3_object_metadata.status = 'PENDING_UPLOAD'`。

---

### Step 2：簽發各分片預簽名上傳網址（`TC-MPU-04`）

- **目的**：分別為 `partNumber = 1` 與 `partNumber = 2` 取得專屬預簽名 PUT 連結（實務上前端可同時並行請求）。
- **Request Data**（將 `{uploadId}` 替換為 Step 1 實際回傳值）：
  ```http
  GET /api/v1/multipart-uploads/{uploadId}/parts/1/presigned-url?expiryMinutes=20 HTTP/1.1
  Host: localhost:8080
  ```
  ```http
  GET /api/v1/multipart-uploads/{uploadId}/parts/2/presigned-url?expiryMinutes=20 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果（兩次皆為 `200 OK`）**：
  ```json
  {
    "fileId": "{fileId}",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_backup-2026.tar.gz",
    "url": "http://localhost:9000/s3-test-bucket/...?partNumber=1&uploadId={uploadId}&X-Amz-Algorithm=AWS4-HMAC-SHA256&...&X-Amz-Expires=1200&X-Amz-Signature=<64-hex>",
    "expiryMinutes": 20
  }
  ```
- **檢查點**：分別記下 Part 1 與 Part 2 的 `url`（`{part1Url}`、`{part2Url}`）。

---

### Step 3：直傳各分片至 S3 並紀錄回應的 `ETag`

> [!IMPORTANT]
> **這一步不經過本系統（`localhost:8080`）！**  
> Swagger UI 上沒有分片 `PUT` 端點。請用 **PowerShell、`curl` 或 Postman** 直接將 `part1.bin`、`part2.bin` 以純二進位（`binary`）PUT 到 Step 2 取得的 `{part1Url}` 與 `{part2Url}`，並**務必記下兩次回應 Header 中的 `ETag`**（給 Step 4 合併用）。

- **方式 A：PowerShell（推薦）**
  ```powershell
  $r1 = Invoke-WebRequest -Method Put -Uri "<貼上 part1Url>" -InFile ".\part1.bin"
  $r2 = Invoke-WebRequest -Method Put -Uri "<貼上 part2Url>" -InFile ".\part2.bin"
  Write-Host "Part 1 ETag = $($r1.Headers['ETag'])"
  Write-Host "Part 2 ETag = $($r2.Headers['ETag'])"
  ```
- **方式 B：`curl`**
  ```bash
  curl -i -X PUT --data-binary @part1.bin "<貼上 part1Url>"
  curl -i -X PUT --data-binary @part2.bin "<貼上 part2Url>"
  ```
- **方式 C：Postman**
  - Method 選 **`PUT`**、Auth 維持 **`No Auth`**、Body 選 **`binary`** 分別選擇 `part1.bin` 與 `part2.bin` 送出，於回傳的 **Headers 分頁**複製 `ETag` 值。
- **預期結果（S3 直接回應）**：兩次皆回傳 `200 OK` 且 Header 包含 `ETag`（例如 `"d41d8cd98f00b204e9800998ecf8427e"`）。

---

### Step 4：提交所有分片 `ETag` 完成合併（`TC-MPU-08`）

- **目的**：將 Step 3 收集的 `partETags` 送回後端，由 S3 合併成單一完整物件（刻意以 `2 → 1` 亂序提交，同時驗證後端自動依 `partNumber` 遞增排序）。
- **Request Data**（替換 `{uploadId}` 與 Step 3 實際取得的兩組 `ETag`）：
  ```http
  POST /api/v1/multipart-uploads/{uploadId}/complete HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "partETags": {
      "2": "\"<貼上 Part 2 ETag>\"",
      "1": "\"<貼上 Part 1 ETag>\""
    },
    "contentLength": 12582912
  }
  ```
- **預期結果（`200 OK`）**：
  ```json
  {
    "uploadId": "{uploadId}",
    "fileId": "{fileId}",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_backup-2026.tar.gz",
    "status": "COMPLETED",
    "updatedAt": "2026-12-25T17:05:00"
  }
  ```
- **檢查點**：
  - `s3_multipart_upload_session.status` 更新為 **`COMPLETED`**。
  - `s3_object_metadata.status` 更新為 **`ACTIVE`**、`content_length = 12582912`。
  - 可透過 `GET /api/v1/files/{fileId}/content` 下載合併後的完整 12 MB 檔案。

---

### 一鍵跑完 Happy Path（PowerShell 完整腳本）

直接於專案根目錄執行以下腳本，自動完成生檔、初始化、兩片直傳、合併與 SHA-256 位元組一致性驗證：

```powershell
# Step 0：產生 6 MB + 6 MB 測試檔並計算原始合併 SHA-256
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$b1 = New-Object byte[] (6MB); $rng.GetBytes($b1); [IO.File]::WriteAllBytes(".\part1.bin", $b1)
$b2 = New-Object byte[] (6MB); $rng.GetBytes($b2); [IO.File]::WriteAllBytes(".\part2.bin", $b2)
[IO.File]::WriteAllBytes(".\origin-12m.bin", $b1 + $b2)
$originHash = (Get-FileHash .\origin-12m.bin -Algorithm SHA256).Hash

# Step 1：初始化分段上傳
$init = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/multipart-uploads" `
  -ContentType "application/json" `
  -Body '{"tenantId":"tenant-a","bucket":"s3-test-bucket","originalFileName":"backup-2026.tar.gz","contentType":"application/gzip"}'
Write-Host "Step 1 OK -> uploadId = $($init.uploadId), fileId = $($init.fileId)"

# Step 2：簽發 Part 1 與 Part 2 預簽名網址
$p1 = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/parts/1/presigned-url?expiryMinutes=20"
$p2 = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/parts/2/presigned-url?expiryMinutes=20"

# Step 3：直傳兩片至 S3 並取得 ETag（不經過後端）
$etag1 = (Invoke-WebRequest -Method Put -Uri $p1.url -InFile ".\part1.bin").Headers["ETag"]
$etag2 = (Invoke-WebRequest -Method Put -Uri $p2.url -InFile ".\part2.bin").Headers["ETag"]
Write-Host "Step 3 OK -> ETag1 = $etag1, ETag2 = $etag2"

# Step 4：刻意以 2 -> 1 順序送出合併
$completeBody = @{
  partETags     = @{ "2" = "$etag2"; "1" = "$etag1" }
  contentLength = (Get-Item .\origin-12m.bin).Length
} | ConvertTo-Json
$done = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/complete" `
  -ContentType "application/json" `
  -Body $completeBody
Write-Host "Step 4 OK -> status = $($done.status)"

# 驗證：下載合併檔並比對 SHA-256
Invoke-WebRequest -Method Get -Uri "http://localhost:8080/api/v1/files/$($init.fileId)/content" -OutFile ".\merged-12m.bin"
$mergedHash = (Get-FileHash .\merged-12m.bin -Algorithm SHA256).Hash
Write-Host "SHA-256 Match = $($originHash -eq $mergedHash) ($mergedHash)"
```

---

## 二、主動中止分段上傳流程（Abort Path：`TC-MPU-13`）

當使用者上傳到一半按下「取消」時，應主動通知後端中止，釋放 S3 已佔用的暫存分片空間：

1. 先執行一次 **Step 1（`POST /api/v1/multipart-uploads`）** 取得新的 `{abortUploadId}`（狀態為 `INITIATED`）。
2. 呼叫中止端點：
   ```http
   DELETE /api/v1/multipart-uploads/{abortUploadId} HTTP/1.1
   Host: localhost:8080
   ```
3. **預期結果**：
   - **HTTP Status**：`204 No Content`（Response Body 為空）。
   - **資料庫與儲存驗證**：S3 已釋放該 `uploadId` 所有暫存分片；`s3_multipart_upload_session.status` 與 `s3_object_metadata.status` 同步更新為 **`ABORTED`**。

---

## 三、異常與邊界驗證（Error / Negative Cases）

| 案例編號 | 端點與異常輸入 | 預期 HTTP Status | 預期錯誤代碼（`code`） | 預期錯誤訊息重點 |
| :--- | :--- | :---: | :--- | :--- |
| **`TC-MPU-02`** | `POST /api/v1/multipart-uploads`<br>`{"tenantId":"tenant-a","originalFileName":""}` | `400 Bad Request` | `INVALID_REQUEST` | `originalFileName: originalFileName 不可為空` |
| **`TC-MPU-03`** | `POST /api/v1/multipart-uploads`<br>目標 Bucket 尚未建立或 S3 連線中斷 | `502 Bad Gateway` | `STORAGE_ERROR` | 目標 Bucket 不存在或初始化分段上傳失敗（交易回滾不留孤兒紀錄） |
| **`TC-MPU-05`** | `GET .../parts/0/presigned-url`（或 `10001`） | `502 Bad Gateway` | `STORAGE_ERROR` | `分段序號 partNumber 必須介於 1 與 10000 之間` |
| **`TC-MPU-06`** | `GET /api/v1/multipart-uploads/missing-id/parts/1/presigned-url` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的分段上傳工作階段: missing-id` |
| **`TC-MPU-07`** | 對已 `COMPLETED` 或 `ABORTED` 的 `uploadId` 再次申請分片 URL | `502 Bad Gateway` | `STORAGE_ERROR` | `分段上傳工作階段 [...] 目前狀態為 [COMPLETED]，無法執行此操作` |
| **`TC-MPU-09`** | `POST .../{uploadId}/complete`<br>`{"partETags": {}, "contentLength": 100}` | `400 Bad Request` | `INVALID_REQUEST` | `partETags: partETags 不可為空` |
| **`TC-MPU-10`** | `POST .../{uploadId}/complete`<br>`{"partETags": {"1": "\"etag\""}, "contentLength": -5}` | `400 Bad Request` | `INVALID_REQUEST` | `contentLength: contentLength 不可小於 0` |
| **`TC-MPU-11`** | `POST /api/v1/multipart-uploads/missing-id/complete` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的分段上傳工作階段: missing-id` |
| **`TC-MPU-12`** | 對已完成（`COMPLETED`）的工作階段重複呼叫 `/complete` | `502 Bad Gateway` | `STORAGE_ERROR` | `分段上傳工作階段 [...] 目前狀態為 [COMPLETED]，無法執行此操作` |
| **`TC-MPU-14`** | `DELETE /api/v1/multipart-uploads/missing-id` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的分段上傳工作階段: missing-id` |
| **`TC-MPU-15`** | 對已 `COMPLETED` 或 `ABORTED` 的工作階段再次呼叫 `DELETE` | `502 Bad Gateway` | `STORAGE_ERROR` | `分段上傳工作階段 [...] 目前狀態為 [ABORTED]，無法執行此操作` |
