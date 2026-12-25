# 分冊五：兩段式檔案上傳與正式綁定測試情境（`FileStorageController`）

> **所屬端點**：`POST /api/v1/files/staging/presigned-upload`、`POST /api/v1/files/{fileId}/bind`  
> **架構設計參考**：[two-phase-file-upload-analysis.md](../architecture/two-phase-file-upload-analysis.md)（Staging Bucket ＋ TCC 三段式短交易 ＋ 逾時對帳補償）  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)，並手動建立 **`s3-temp-bucket`**（必建暫存區）與 **`s3-test-bucket`**（必建正式區）；測自訂正式桶 `TC-2P-07`/`08` 時選建 `s3-formal-archive`。  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 流程總覽（先看懂這張表再動手）

兩段式上傳讓前端先將檔案傳進**隔離暫存桶（`s3-temp-bucket`）**，直到使用者真正送出業務表單時，才由後端搬遷晉升至**正式桶（`s3-test-bucket`）**並清除暫存檔：

| 步驟 | 呼叫對象 | 動作 | 關鍵輸入 | 關鍵產出（傳給下一步） | 測試工具 |
| :---: | :--- | :--- | :--- | :--- | :--- |
| **Step 1** | 本系統 `:8080` | `POST /api/v1/files/staging/presigned-upload` | 檔名 `manual.pdf` | **`fileId`** + **`tempPutUrl`**（強制指向 `s3-temp-bucket`，DB = `PENDING_UPLOAD`） | Swagger UI / Postman |
| **Step 2** | **S3 / MinIO `:9000`** *(不經後端)* | `PUT {tempPutUrl}` | 本機檔 `manual.pdf` | S3 回 `200 OK`（暫存檔寫入 `s3-temp-bucket`） | PowerShell / Postman / `curl.exe` |
| **Step 3** | 本系統 `:8080` | `POST /api/v1/files/{fileId}/bind` | Step 1 的 **`fileId`** | 跨桶搬遷 `s3-temp-bucket` → **`s3-test-bucket`**、刪暫存檔、DB 轉 **`ACTIVE`** | Swagger UI / Postman |
| **Step 4** | 本系統 `:8080` + Console | 下載檔案 & 檢查雙桶 | Step 1 的 **`fileId`** | 正式桶可下載且有檔、暫存桶已自動清空 | 瀏覽器 / MinIO Console |

---

## 一、Happy Path 主流程（照 Step 1 → 4 順序一次跑完）

### Step 1：向後端申請暫存區預簽名上傳網址（`TC-2P-01`）

- **目的**：由後端在暫存區（`s3-temp-bucket`）預留上傳路徑並簽發限時 PUT 網址（前端無法自行指定正式桶）。
- **Request Data**（於 Swagger UI 或 Postman 呼叫本系統 `localhost:8080`）：
  ```http
  POST /api/v1/files/staging/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "originalFileName": "manual.pdf",
    "contentType": "application/pdf",
    "expiryMinutes": 10
  }
  ```
- **預期結果（`201 Created`）**：
  ```json
  {
    "fileId": "<系統現場產生的隨機 UUID，以下記為 {fileId}>",
    "bucket": "s3-temp-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_manual.pdf",
    "url": "http://localhost:9000/s3-temp-bucket/tenant-a/2026/12/25/{fileId}_manual.pdf?X-Amz-Algorithm=AWS4-HMAC-SHA256&...&X-Amz-Expires=600&X-Amz-Signature=<64-hex>",
    "expiryMinutes": 10
  }
  ```
- **檢查點**：
  - 記下回傳的 **`fileId`**（給 Step 3、4 用）與 **`url`**（記為 `{tempPutUrl}`，給 Step 2 用，**有效 10 分鐘**）。
  - H2 `s3_object_metadata`：`bucket = 's3-temp-bucket'`、`target_bucket = NULL`、`status = 'PENDING_UPLOAD'`、`version = 0`。

---

### Step 2：直傳本機檔案至暫存區 `s3-temp-bucket`（`TC-2P-05` 上半）

> [!IMPORTANT]
> **這一步不經過本系統（`localhost:8080`）！**  
> Swagger UI 上不會有這支 `PUT` API。請用 **PowerShell、`curl.exe` 或 Postman** 將本機檔案 `doc/testing/testData/manual.pdf` 直接送到 Step 1 回傳的 `{tempPutUrl}`（直連 `localhost:9000` 的 `s3-temp-bucket`）。

任選一種方式執行即可：

- **方式 A：PowerShell（推薦，於專案根目錄執行）**
  ```powershell
  $tempPutUrl = "<貼上 Step 1 回傳的 url>"
  $filePath = ".\doc\testing\testData\manual.pdf"
  Invoke-WebRequest -Method Put -Uri $tempPutUrl -InFile $filePath -ContentType "application/pdf"
  ```
- **方式 B：`curl.exe`（Windows PowerShell）**
  ```powershell
  curl.exe -i -X PUT --upload-file ".\doc\testing\testData\manual.pdf" -H "Content-Type: application/pdf" "<貼上 Step 1 回傳的 url>"
  ```
- **方式 C：Postman**
  - Method 選 **`PUT`**、Auth 維持 **`No Auth`**、Body 選 **`binary`**（勿選 `form-data`），挑選 `doc/testing/testData/manual.pdf` 後貼上 `{tempPutUrl}` 送出。
- **預期結果（MinIO / RustFS 直接回應）**：`200 OK` 且 Header 含 `ETag`。此時 MinIO / RustFS Console 的 **`s3-temp-bucket`** 可看到該暫存檔，而 **`s3-test-bucket` 仍完全乾淨無此檔**。

---

### Step 3：提交業務表單，呼叫 `/bind` 跨桶搬遷至正式區（`TC-2P-05` 下半）

- **目的**：模擬使用者按下表單「送出」，後端以三段式短交易（`TX1 INITIALIZED` → 交易外 `Copy + Delete` → `TX2 ACTIVE`）將檔案從 `s3-temp-bucket` 晉升至 `s3-test-bucket`。
- **Request Data**（**請將 `{fileId}` 替換為 Step 1 實際收到的 UUID**）：
  ```http
  POST /api/v1/files/{fileId}/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "targetBucket": "s3-test-bucket",
    "contentLength": 242360
  }
  ```
  > `tenantId`（選填，有填會檢核租戶歸屬防越權）、`targetBucket`（選填，未填預設 `s3-test-bucket`）、`contentLength`（選填）。
- **預期結果（`200 OK`）**：
  ```json
  {
    "fileId": "{fileId}",
    "tenantId": "tenant-a",
    "bucket": "s3-test-bucket",
    "objectKey": "tenant-a/2026/12/25/{fileId}_manual.pdf",
    "originalFileName": "manual.pdf",
    "contentType": "application/pdf",
    "contentLength": 242360,
    "status": "ACTIVE",
    "createdAt": "2026-12-25T19:40:00",
    "updatedAt": "2026-12-25T19:41:00"
  }
  ```

---

### Step 4：雙桶搬遷與資料庫最終驗收

1. **MinIO / RustFS Console 驗證**：
   - **`s3-test-bucket`**（正式區）：已出現 `tenant-a/2026/12/25/{fileId}_manual.pdf`。
   - **`s3-temp-bucket`**（暫存區）：原暫存檔已被自動刪除。
2. **正式下載／預覽驗證**：於瀏覽器新分頁開啟 `http://localhost:8080/api/v1/files/{fileId}/content?download=false`，可正常預覽 `manual.pdf`。
3. **H2 Console 驗證**：`bucket = 's3-test-bucket'`、`target_bucket = NULL`、`status = 'ACTIVE'`、`version` 已遞增（代表經過 TX1 → TX2）。

---

### 一鍵跑完 Happy Path（PowerShell 完整腳本）

於專案根目錄直接執行，自動串完 Step 1 → Step 4 並加測冪等重送：

```powershell
$filePath = ".\doc\testing\testData\manual.pdf"
$fileSize = (Get-Item $filePath).Length

# Step 1：申請暫存區（s3-temp-bucket）預簽名 PUT 網址
$step1 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/staging/presigned-upload" `
  -ContentType "application/json" `
  -Body '{"tenantId":"tenant-a","originalFileName":"manual.pdf","contentType":"application/pdf","expiryMinutes":10}'
Write-Host "[Step 1] OK -> fileId=$($step1.fileId), tempBucket=$($step1.bucket)"

# Step 2：直傳本機檔案至 s3-temp-bucket（不經過後端）
$putResp = Invoke-WebRequest -Method Put -Uri $step1.url -InFile $filePath -ContentType "application/pdf"
Write-Host "[Step 2] OK -> S3 Status=$($putResp.StatusCode), ETag=$($putResp.Headers['ETag'])"

# Step 3：表單送出正式綁定（跨桶搬遷 s3-temp-bucket -> s3-test-bucket）
$bindBody = @{
  tenantId      = "tenant-a"
  targetBucket  = "s3-test-bucket"
  contentLength = $fileSize
} | ConvertTo-Json
$step3 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/$($step1.fileId)/bind" `
  -ContentType "application/json" `
  -Body $bindBody
Write-Host "[Step 3] OK -> formalBucket=$($step3.bucket), status=$($step3.status)"

# Step 4：驗證冪等重送（重複呼叫 /bind 應零搬遷直接回 200 ACTIVE）
$rebind = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/$($step1.fileId)/bind" `
  -ContentType "application/json" `
  -Body $bindBody
Write-Host "[Step 4] Idempotent re-bind OK -> bucket=$($rebind.bucket), status=$($rebind.status)"
Write-Host "預覽網址：http://localhost:8080/api/v1/files/$($step1.fileId)/content?download=false"
```

---

## 二、選填參數、自訂正式桶與冪等變體（Variant Cases）

| 案例編號 | 端點與請求方式 | 預期結果 |
| :--- | :--- | :--- |
| **`TC-2P-02`** | `POST /api/v1/files/staging/presigned-upload`<br>僅傳必填 `{"originalFileName": "avatar.png"}` | `201 Created`：`bucket = "s3-temp-bucket"`、`tenantId = "default"`、`expiryMinutes = 15`（`X-Amz-Expires=900`） |
| **`TC-2P-06`** | `POST /api/v1/files/{fileId}/bind`<br>完全省略 Request Body（或傳 `{}`） | `200 OK`：自動導向預設正式區 `s3-test-bucket`，`status = "ACTIVE"` |
| **`TC-2P-07`** | `POST /api/v1/files/{fileId}/bind`<br>`{"targetBucket": "s3-formal-archive", "contentLength": 51200}` | `200 OK`：搬遷至自訂正式區 `s3-formal-archive`（須先手動建立）並轉 `ACTIVE` |
| **`TC-2P-08A`** | 對已 `ACTIVE`（且位於 `s3-test-bucket`）的檔案**以相同正式桶**重送 `/bind` | `200 OK`：冪等直接回傳既有 `FileBoundResource`，不觸發重複 S3 搬遷 |
| **`TC-2P-08B`** | 對已 `ACTIVE`（位於 `s3-test-bucket`）的檔案**改指定不同正式桶** `s3-formal-archive` 重送 `/bind` | `502 Bad Gateway`（`STORAGE_ERROR`）：拒絕重複變更正式區 Bucket |

---

## 三、異常、防越權與補償／GC 驗證（Error & Recovery Cases）

### 3.1 API 異常與防禦速查表

| 案例編號 | 端點與異常情境 | 預期 HTTP Status | 預期 `code` | 預期行為／錯誤訊息重點 |
| :--- | :--- | :---: | :--- | :--- |
| **`TC-2P-03`** | `POST /staging/presigned-upload`<br>空檔名 `{"originalFileName": "   "}` 或 `expiryMinutes: 0` / `1441` | `400 Bad Request` | `INVALID_REQUEST` | Jakarta Validation 欄位檢核失敗 |
| **`TC-2P-04`** | `POST /staging/presigned-upload`<br>暫存桶 `s3-temp-bucket` 尚未手動建立 | `502 Bad Gateway` | `STORAGE_ERROR` | `目標 Bucket 不存在，請先於物件儲存服務手動建立: s3-temp-bucket`（不寫 DB） |
| **`TC-2P-09`** | `POST /{fileId}/bind`（**IDOR 租戶防越權**）<br>檔案屬 `tenant-a`，請求卻帶 `{"tenantId": "tenant-b"}` | `400 Bad Request` | `INVALID_REQUEST` | `無權綁定其他租戶的暫存檔案: {fileId}` |
| **`TC-2P-10A`** | `POST /{fileId}/bind`（**異常情境 A**）<br>執行完 Step 1 但跳過 Step 2（尚未 PUT 暫存檔）即綁定 | `502 Bad Gateway` | `STORAGE_ERROR` | `暫存區尚未找到對應上傳檔案，無法執行綁定: ...`（DB 維持 `PENDING_UPLOAD`） |
| **`TC-2P-10B`** | `POST /api/v1/files/missing-2p-id/bind` | `404 Not Found` | `FILE_NOT_FOUND` | `找不到指定的檔案中繼資料: missing-2p-id` |
| **`TC-2P-11`** | `POST /{fileId}/bind`（**異常情境 B：搬遷失敗＋重試**）<br>跨桶 `CopyObject` 逾時或失敗後，恢復並重新呼叫 `/bind` | 首次 `502`<br>重試 `200 OK` | 首次 `STORAGE_ERROR` | 首次獨立短交易標記 `FAILED` 且**保留暫存檔**；重試允許 `FAILED → INITIALIZED → ACTIVE` |
| **`TC-2P-12`** | **CAS 併發重複送出** 或對 `ABORTED` 檔案呼叫 `/bind` | `502 Bad Gateway` | `STORAGE_ERROR` | 僅單一請求能 CAS 搶鎖進入 `INITIALIZED`，其餘與非法狀態一律阻擋 |

### 3.2 `TC-2P-13`：異常情境 C（搬遷成功但 DB 更新失敗／逾時 `INITIALIZED` 對帳補償）

可於 H2 Console（`http://localhost:8080/h2-console`）模擬超過 5 分鐘仍停留在 `INITIALIZED` 的紀錄，等待 `SchedulingConfig`（每 60 秒）自動執行 `reconcileStaleInitializedFiles()` 修復：

```sql
UPDATE s3_object_metadata
SET status = 'INITIALIZED',
    target_bucket = 's3-test-bucket',
    updated_at = DATEADD('MINUTE', -10, CURRENT_TIMESTAMP)
WHERE file_id = '<fileId>';
```

| 分歧情境 | 正式區物件 | 暫存區物件 | 排程對帳補償動作 | 最終 DB 狀態 |
| :--- | :---: | :---: | :--- | :---: |
| **Case 1：搬遷成功但 DB 斷線** | 存在 | 可能殘留 | 免重複 Copy；Best-Effort 刪除暫存檔；CAS 補寫正式區 `bucket` | **`ACTIVE`** |
| **Case 2：TX1 成功後 Pod 崩潰** | 不存在 | 存在 | 冪等重試 `Copy(Temp → Formal)` ＋ Best-Effort 刪除暫存檔 | **`ACTIVE`**（重試失敗轉 `FAILED`） |
| **Case 3：暫存檔已過期遭清除** | 不存在 | 不存在 | 記錄 `WARN` 並轉標記失敗 | **`FAILED`** |

### 3.3 `TC-2P-14`：棄單孤兒暫存檔之 Lifecycle Policy 自動回收

1. 執行 Step 1 + Step 2 將檔案 PUT 進 `s3-temp-bucket`，但**刻意不呼叫 Step 3 `/bind`**（模擬使用者放棄表單）。
2. 確認 `s3-test-bucket`（正式區）完全零污染。
3. 確認 `s3-temp-bucket` 已依 [bucket-setup-guide.md 第 5 節](../guide/bucket-setup-guide.md#5-兩段式上傳暫存區s3-temp-bucket與-lifecycle-policy-設定) 設定 24 小時 `Expiration` ＋ `AbortIncompleteMultipartUpload` Lifecycle Policy，由儲存引擎自動回收過期暫存檔。
