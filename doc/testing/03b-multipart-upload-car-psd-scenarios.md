# 分冊三（實戰範例）：`CAR.psd`（25.83 MB）大檔案分段上傳專屬測試情境

> **測試目標檔案**：[testData/CAR.psd](testData/CAR.psd)（Photoshop `.psd`，精準大小 **`27,084,547` bytes ≈ `25.83 MB`**）  
> **通用分段上傳規範**：[03-multipart-upload-scenarios.md](03-multipart-upload-scenarios.md)  
> **架構設計說明**：[multipart-upload-design.md](../architecture/multipart-upload-design.md)  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)（必建 `s3-test-bucket`）  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 檔案切分規格與流程總覽

本實戰劇本將 `CAR.psd`（`27,084,547` bytes）切為 **3 個分片**（前兩片各 10 MB，完全符合 S3 協議「非最後一片 ≥ 5 MB」規則）：

| 分片編號（`partNumber`） | 暫存檔名 | 位元組長度（Bytes） | 約略大小 | 備註 |
| :---: | :--- | :---: | :---: | :--- |
| **Part 1** | `car_part1.bin` | `10,485,760` | `10.00 MB` | 符合 ≥ 5 MB 規則 |
| **Part 2** | `car_part2.bin` | `10,485,760` | `10.00 MB` | 符合 ≥ 5 MB 規則 |
| **Part 3** | `car_part3.bin` | `6,113,027` | `5.83 MB` | 最後一片 |
| **合計** | `CAR.psd` | **`27,084,547`** | **`25.83 MB`** | 合併後須與原檔 SHA-256 完全一致 |

### 執行步驟總覽

| 步驟 | 呼叫對象 | 動作 | 關鍵產出（傳給下一步） |
| :---: | :--- | :--- | :--- |
| **Step 0** | 本機 PowerShell | 將 `CAR.psd` 切出 3 片暫存檔並算原檔 SHA-256 | `car_part1~3.bin`、`originHash` |
| **Step 1** | 本系統 `:8080` | `POST /api/v1/multipart-uploads` | **`uploadId`**、**`fileId`** |
| **Step 2** | 本系統 `:8080` | `GET .../parts/{1,2,3}/presigned-url` | **`url1`**、**`url2`**、**`url3`** |
| **Step 3** | **S3 / MinIO `:9000`** *(不經後端)* | `PUT` 3 片分片直傳至 S3 | **`ETag_1`**、**`ETag_2`**、**`ETag_3`** |
| **Step 4** | 本系統 `:8080` | `POST .../{uploadId}/complete`（亂序 `3 → 1 → 2`） | S3 合併完成（雙表 `COMPLETED` / `ACTIVE`） |
| **Step 5** | 本系統 `:8080` + H2 | 下載 `CAR_merged.psd` 比對 SHA-256 與檢查 H2 雙表 | 驗證 100% 位元組無損 |

---

## 一、Happy Path 主流程（照 Step 0 → 5 逐步實測）

### Step 0：切分 `CAR.psd` 為 3 片並紀錄原檔雜湊

> [!NOTE]
> **關鍵觀念：分片切分一律由「前端（呼叫端）」負責，不透過後端切！**  
> 若交由 Spring Boot 切分，前端必須先把整份大檔傳進後端，反而喪失保護後端頻寬與斷點續傳的意義。  
> 下方 PowerShell 只是於「無前端網頁時」在本機模擬切塊；在真實瀏覽器前端（React / Vue / 原生 JS）中，直接使用 `file.slice(offset, offset + 10 * 1024 * 1024)` 即可零拷貝切片並直傳至 S3，**不會在硬碟額外產生 `.bin` 暫存檔**。

於專案根目錄執行 PowerShell（分片輸出至系統 `$env:TEMP`，不污染專案目錄）：

```powershell
$src = ".\doc\testing\testData\CAR.psd"
$all = [IO.File]::ReadAllBytes($src)
$originHash = (Get-FileHash $src -Algorithm SHA256).Hash

$chunk = 10MB
[IO.File]::WriteAllBytes("$env:TEMP\car_part1.bin", $all[0..($chunk - 1)])
[IO.File]::WriteAllBytes("$env:TEMP\car_part2.bin", $all[$chunk..(2 * $chunk - 1)])
[IO.File]::WriteAllBytes("$env:TEMP\car_part3.bin", $all[(2 * $chunk)..($all.Length - 1)])

Write-Host "CAR.psd Total Bytes = $($all.Length)"
Write-Host "CAR.psd SHA-256     = $originHash"
Get-Item "$env:TEMP\car_part*.bin" | Select-Object Name, Length
```

---

### Step 1：初始化 `CAR.psd` 分段上傳（`TC-CAR-01`）

- **Request Data**（於 Swagger UI 或 Postman 呼叫本系統 `localhost:8080`）：
  ```http
  POST /api/v1/multipart-uploads HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "bucket": "s3-test-bucket",
    "originalFileName": "CAR.psd",
    "contentType": "image/vnd.adobe.photoshop"
  }
  ```
- **預期結果（`201 Created`）**：
  ```json
  {
    "uploadId": "<系統回傳的 S3 UploadId，記為 {uploadId}>",
    "fileId": "<系統產生的隨機 UUID，記為 {fileId}>",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_CAR.psd",
    "originalFileName": "CAR.psd",
    "status": "INITIATED",
    "createdAt": "2026-12-25T18:00:00"
  }
  ```
- **檢查點**：H2 `s3_multipart_upload_session.status = 'INITIATED'`、`s3_object_metadata.status = 'PENDING_UPLOAD'`。

---

### Step 2：簽發 3 片分片預簽名上傳網址（`TC-CAR-02`）

- **Request Data**（將 `{uploadId}` 替換為 Step 1 實際回傳值，依序或並行呼叫三次）：
  ```http
  GET /api/v1/multipart-uploads/{uploadId}/parts/1/presigned-url?expiryMinutes=20 HTTP/1.1
  Host: localhost:8080
  ```
  ```http
  GET /api/v1/multipart-uploads/{uploadId}/parts/2/presigned-url?expiryMinutes=20 HTTP/1.1
  Host: localhost:8080
  ```
  ```http
  GET /api/v1/multipart-uploads/{uploadId}/parts/3/presigned-url?expiryMinutes=20 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果（三次皆為 `200 OK`）**：各自回傳帶有 `?partNumber={1|2|3}&uploadId={uploadId}&X-Amz-Expires=1200&X-Amz-Signature=...` 的預簽名 PUT 網址（記為 `{url1}`、`{url2}`、`{url3}`）。

**註. 要個別記住 url 資訊**

---

### Step 3：將 3 片分片直傳至 S3 並收集 `ETag`（`TC-CAR-03`）

> [!IMPORTANT]
> **這一步不經過本系統（`localhost:8080`）！**  
> Swagger UI 上不會有這三支 `PUT` 端點。請用 **PowerShell、`curl` 或 Postman（Method 選 `PUT`、Auth 維持 `No Auth`、Body 選 `binary`）** 直接將三片上傳至 MinIO／RustFS（`:9000`），並記下各自回應 Header 的 `ETag`。

- **方式 A：PowerShell**
  ```powershell
  $r1 = Invoke-WebRequest -Method Put -Uri "<貼上 url1>" -InFile "$env:TEMP\car_part1.bin"
  $r2 = Invoke-WebRequest -Method Put -Uri "<貼上 url2>" -InFile "$env:TEMP\car_part2.bin"
  $r3 = Invoke-WebRequest -Method Put -Uri "<貼上 url3>" -InFile "$env:TEMP\car_part3.bin"
  Write-Host "Part 1 ETag = $($r1.Headers['ETag'])"
  Write-Host "Part 2 ETag = $($r2.Headers['ETag'])"
  Write-Host "Part 3 ETag = $($r3.Headers['ETag'])"
  ```
- **方式 B：`curl`**
  ```bash
  curl -i -X PUT --data-binary @"$TEMP/car_part1.bin" "<貼上 url1>"
  curl -i -X PUT --data-binary @"$TEMP/car_part2.bin" "<貼上 url2>"
  curl -i -X PUT --data-binary @"$TEMP/car_part3.bin" "<貼上 url3>"
  ```
- **預期結果（S3 直接回應）**：三次皆為 `200 OK`，各自帶回 `ETag` Header（記為 `ETag_1`、`ETag_2`、`ETag_3`）。

**註. 要個別記住 ETag 資訊**

---

### Step 4：亂序提交 3 片 `ETag` 完成合併（`TC-CAR-04`）

- **目的**：刻意以 **`3 → 1 → 2`** 亂序提交 `partETags`，同步驗證後端 `S3BlobStorageManagerAdapter` 自動依 `partNumber` 遞增排序後通知 S3 合併。
- **Request Data**（替換 `{uploadId}` 與 Step 3 實際取得的 3 組 `ETag`）：
  ```http
  POST /api/v1/multipart-uploads/{uploadId}/complete HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "partETags": {
      "3": "\"<貼上 ETag_3（若原值已含雙引號請勿重複加）>\"",
      "1": "\"<貼上 ETag_1>\"",
      "2": "\"<貼上 ETag_2>\""
    },
    "contentLength": 27084547
  }
  ```
- **預期結果（`200 OK`）**：
  ```json
  {
    "uploadId": "{uploadId}",
    "fileId": "{fileId}",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_CAR.psd",
    "status": "COMPLETED",
    "updatedAt": "2026-12-25T18:03:00"
  }
  ```

---

### Step 5：下載合併檔驗證 SHA-256 與 H2 雙表狀態（`TC-CAR-05`）

1. **透過 API 下載合併後的 `CAR.psd` 並比對雜湊**：
   ```powershell
   $merged = "$env:TEMP\CAR_merged.psd"
   Invoke-WebRequest -Method Get -Uri "http://localhost:8080/api/v1/files/{fileId}/content" -OutFile $merged
   $mergedHash = (Get-FileHash $merged -Algorithm SHA256).Hash
   Write-Host "Merged Bytes  = $((Get-Item $merged).Length) (預期 27084547)"
   Write-Host "SHA-256 Match = $($originHash -eq $mergedHash)"
   ```
   - **預期結果**：下載檔大小精準為 **`27,084,547` bytes**，且 `SHA-256 Match = True`（用 Photoshop 開啟亦完全正常）。
2. **於 H2 Console（`http://localhost:8080/h2-console`）確認雙表狀態**：
   ```sql
   SELECT file_id, bucket, original_file_name, content_length, status
   FROM s3_object_metadata
   WHERE original_file_name = 'CAR.psd';

   SELECT upload_id, file_id, status
   FROM s3_multipart_upload_session
   WHERE original_file_name = 'CAR.psd';
   ```
   - **預期結果**：`s3_object_metadata` 為 `status = 'ACTIVE'`、`content_length = 27084547`；`s3_multipart_upload_session` 為 `status = 'COMPLETED'`。

---

### 一鍵跑完 `CAR.psd` 全流程（PowerShell 完整驗收腳本）

於專案根目錄直接貼上執行，全自動完成切分、3 片上傳、亂序合併、SHA-256 驗收並清理暫存檔：

```powershell
$src = ".\doc\testing\testData\CAR.psd"
$all = [IO.File]::ReadAllBytes($src)
$originHash = (Get-FileHash $src -Algorithm SHA256).Hash

$chunk = 10MB
$p1 = "$env:TEMP\car_part1.bin"
$p2 = "$env:TEMP\car_part2.bin"
$p3 = "$env:TEMP\car_part3.bin"
$merged = "$env:TEMP\CAR_merged.psd"

try {
  # Step 0：切出 3 片（10 MB + 10 MB + 5.83 MB）
  [IO.File]::WriteAllBytes($p1, $all[0..($chunk - 1)])
  [IO.File]::WriteAllBytes($p2, $all[$chunk..(2 * $chunk - 1)])
  [IO.File]::WriteAllBytes($p3, $all[(2 * $chunk)..($all.Length - 1)])

  # Step 1：初始化分段上傳
  $init = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/multipart-uploads" `
    -ContentType "application/json" `
    -Body '{"tenantId":"tenant-a","bucket":"s3-test-bucket","originalFileName":"CAR.psd","contentType":"image/vnd.adobe.photoshop"}'
  Write-Host "[Step 1] Init OK -> uploadId=$($init.uploadId), fileId=$($init.fileId)"

  # Step 2：簽發 3 片預簽名網址
  $u1 = (Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/parts/1/presigned-url?expiryMinutes=20").url
  $u2 = (Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/parts/2/presigned-url?expiryMinutes=20").url
  $u3 = (Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/parts/3/presigned-url?expiryMinutes=20").url

  # Step 3：直傳 3 片至 S3 並取得 ETag（不經後端）
  $e1 = (Invoke-WebRequest -Method Put -Uri $u1 -InFile $p1).Headers["ETag"]
  $e2 = (Invoke-WebRequest -Method Put -Uri $u2 -InFile $p2).Headers["ETag"]
  $e3 = (Invoke-WebRequest -Method Put -Uri $u3 -InFile $p3).Headers["ETag"]
  Write-Host "[Step 3] Upload Parts OK -> ETag1=$e1, ETag2=$e2, ETag3=$e3"

  # Step 4：刻意以 3 -> 1 -> 2 亂序合併
  $completeBody = @{
    partETags     = @{ "3" = "$e3"; "1" = "$e1"; "2" = "$e2" }
    contentLength = $all.Length
  } | ConvertTo-Json
  $done = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/multipart-uploads/$($init.uploadId)/complete" `
    -ContentType "application/json" `
    -Body $completeBody
  Write-Host "[Step 4] Complete OK -> status=$($done.status)"

  # Step 5：下載合併檔並比對位元組長度與 SHA-256
  Invoke-WebRequest -Method Get -Uri "http://localhost:8080/api/v1/files/$($init.fileId)/content" -OutFile $merged
  $mergedHash = (Get-FileHash $merged -Algorithm SHA256).Hash
  Write-Host "[Step 5] Bytes=$($all.Length) vs $((Get-Item $merged).Length), SHA-256 Match=$($originHash -eq $mergedHash)"
}
finally {
  Remove-Item $p1, $p2, $p3, $merged -ErrorAction SilentlyContinue
}
```

---

## 二、`CAR.psd` 進階與異常情境驗證

| 案例編號 | 測試情境與操作方式 | 預期結果 |
| :--- | :--- | :--- |
| **`TC-CAR-06`** | **單片覆寫重傳（模擬 Part 2 傳輸異常重試）**<br>於 Step 3 傳完 Part 1~3 後，再次用 `{url2}` 重傳一次 `car_part2.bin` 並以最後一次回傳的 `ETag_2` 送出 Step 4 合併 | S3 安全覆寫 `partNumber = 2`，合併回傳 `200 OK`，下載後 SHA-256 與原 `CAR.psd` 完全一致 |
| **`TC-CAR-07`** | **上傳到一半取消（Abort Path）**<br>重新執行 Step 1 取得新 `{abortUploadId}` → 僅上傳 `car_part1.bin`（10 MB）→ 呼叫 `DELETE /api/v1/multipart-uploads/{abortUploadId}` | 回傳 `204 No Content`；S3 立即釋放已傳之 10 MB 暫存分片；H2 雙表同步更新為 `ABORTED` |
| **`TC-CAR-08`** | **分片過小負向驗證（`EntityTooSmall`）**<br>故意從 `CAR.psd` 切兩片各 `1 MB`（`< 5 MB`）作為 Part 1 與 Part 2 上傳後呼叫 `/complete` | S3 拒絕合併，後端封裝回傳 `502 Bad Gateway`（`code = "STORAGE_ERROR"`，訊息含 `EntityTooSmall`） |
| **`TC-CAR-09`** | **已結束工作階段防呆**<br>對 Step 4 已 `COMPLETED`（或 `TC-CAR-07` 已 `ABORTED`）的 `{uploadId}` 再次請求 Part 4 URL、重複合併或再次中止 | 皆被狀態機攔截，回傳 `502 Bad Gateway`（`code = "STORAGE_ERROR"`，提示目前狀態不可操作） |
