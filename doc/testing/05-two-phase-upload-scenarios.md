# 分冊五：兩段式檔案上傳與正式綁定測試情境（`FileStorageController`）

> **所屬端點**：`POST /api/v1/files/staging/presigned-upload`、`POST /api/v1/files/{fileId}/bind`  
> **架構設計參考**：[two-phase-file-upload-analysis.md](../architecture/two-phase-file-upload-analysis.md)  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 前置準備

請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)，並確認已依 [bucket-setup-guide.md](../guide/bucket-setup-guide.md) 於 RustFS 或 MinIO 手動建立以下 Bucket：
- **暫存區 Bucket（`s3.temp-bucket`，必建）**：`s3-temp-bucket`（建議套用 24 小時自動刪除與 `AbortIncompleteMultipartUpload` Lifecycle Policy）
- **正式區 Bucket（`s3.formal-bucket`，必建）**：`s3-test-bucket`
- **自訂正式區 Bucket（選建，`TC-2P-07` / `TC-2P-08` 用）**：`s3-formal-archive`

---

## 1. 階段一：申請暫存區預簽名上傳網址（`POST /api/v1/files/staging/presigned-upload`）

### `TC-2P-01`：正常申請暫存區 PUT 預簽名網址並建立 `PENDING_UPLOAD` 紀錄

- **Gherkin**：
  - **Given** `s3-temp-bucket` 已手動建立，客戶端欲預先上傳 `contract-2026.pdf`
  - **When** 呼叫 `POST /api/v1/files/staging/presigned-upload` 指定 `tenantId = tenant-a` 與 `expiryMinutes = 10`
  - **Then** 回傳 `201 Created` 且 `bucket` 強制為 `s3-temp-bucket`、URL 時效為 600 秒，H2 寫入 `PENDING_UPLOAD` 紀錄
- **Request Data**：
  ```http
  POST /api/v1/files/staging/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "originalFileName": "contract-2026.pdf",
    "contentType": "application/pdf",
    "expiryMinutes": 10
  }
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "2p0e8400-e29b-41d4-a716-446655440001",
      "bucket": "s3-temp-bucket",
      "objectKey": "tenant-a/2026/12/25/2p0e8400-e29b-41d4-a716-446655440001_contract-2026.pdf",
      "url": "http://localhost:9000/s3-temp-bucket/tenant-a/2026/12/25/2p0e8400-e29b-41d4-a716-446655440001_contract-2026.pdf?X-Amz-Algorithm=AWS4-HMAC-SHA256&...&X-Amz-Expires=600&X-Amz-Signature=<64-hex>",
      "expiryMinutes": 10
    }
    ```
  - **資料庫驗證**：`s3_object_metadata` 寫入 `bucket = 's3-temp-bucket'`、`target_bucket = NULL`、`status = 'PENDING_UPLOAD'`、`version = 0`。

---

### `TC-2P-02`：省略選填欄位（`tenantId`、`contentType`、`expiryMinutes`）套用預設值

- **Request Data**：
  ```http
  POST /api/v1/files/staging/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "originalFileName": "avatar.png"
  }
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "2p0e8400-e29b-41d4-a716-446655440002",
      "bucket": "s3-temp-bucket",
      "objectKey": "default/2026/12/25/2p0e8400-e29b-41d4-a716-446655440002_avatar.png",
      "url": "http://localhost:9000/s3-temp-bucket/default/2026/12/25/2p0e8400-e29b-41d4-a716-446655440002_avatar.png?...&X-Amz-Expires=900&X-Amz-Signature=<64-hex>",
      "expiryMinutes": 15
    }
    ```

---

### `TC-2P-03`：必填欄位缺失或 `expiryMinutes` 超出 1 ~ 1440 分鐘合法範圍

- **Request Data A（空白檔名）**：
  ```http
  POST /api/v1/files/staging/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "originalFileName": "   "
  }
  ```
- **預期結果 A**：`400 Bad Request`
  ```json
  {
    "code": "INVALID_REQUEST",
    "message": "originalFileName: originalFileName 不可為空",
    "timestamp": "2026-12-25T14:10:00"
  }
  ```
- **Request Data B（`expiryMinutes = 0` 或 `1441`）**：
  ```http
  POST /api/v1/files/staging/presigned-upload HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "originalFileName": "contract.pdf",
    "expiryMinutes": 0
  }
  ```
- **預期結果 B**：`400 Bad Request`
  ```json
  {
    "code": "INVALID_REQUEST",
    "message": "expiryMinutes: expiryMinutes 至少為 1 分鐘",
    "timestamp": "2026-12-25T14:10:05"
  }
  ```

---

### `TC-2P-04`：暫存區 Bucket（`s3-temp-bucket`）尚未手動建立

- **前置條件**：RustFS／MinIO 尚未建立 `s3-temp-bucket`。
- **Request Data**：同 `TC-2P-01`。
- **預期結果**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "目標 Bucket 不存在，請先於物件儲存服務手動建立: s3-temp-bucket",
      "timestamp": "2026-12-25T14:11:00"
    }
    ```
  - **資料庫驗證**：不應建立任何中繼資料紀錄。

---

## 2. 階段二：正式綁定與跨桶搬遷（`POST /api/v1/files/{fileId}/bind`）

### `TC-2P-05`：正常流程 Happy Path（暫存區直傳完成 → 跨桶搬遷至正式區並啟用）

- **前置條件**：客戶端已使用 `TC-2P-01` 取得的預簽名 URL，透過 HTTP `PUT` 將 `204800` bytes 檔案上傳至 `s3-temp-bucket`。
- **Gherkin**：
  - **Given** `2p0e8400-e29b-41d4-a716-446655440001` 處於 `PENDING_UPLOAD` 且實體檔存在於 `s3-temp-bucket`
  - **When** 提交業務表單呼叫 `POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440001/bind`
  - **Then** 回傳 `200 OK`，`bucket` 切換為 `s3-test-bucket`、`status` 更新為 `ACTIVE`，且 `s3-temp-bucket` 原暫存檔已刪除
- **Request Data**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440001/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "targetBucket": "s3-test-bucket",
    "contentLength": 204800
  }
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：
    ```json
    {
      "fileId": "2p0e8400-e29b-41d4-a716-446655440001",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/2p0e8400-e29b-41d4-a716-446655440001_contract-2026.pdf",
      "originalFileName": "contract-2026.pdf",
      "contentType": "application/pdf",
      "contentLength": 204800,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T14:00:00",
      "updatedAt": "2026-12-25T14:12:00"
    }
    ```
  - **S3 與資料庫驗證**：
    - `s3-test-bucket` 存在該物件且可透過 `GET /api/v1/files/{fileId}/content` 正常下載。
    - `s3-temp-bucket` 原物件已被刪除。
    - H2 `s3_object_metadata` 中 `bucket = 's3-test-bucket'`、`target_bucket = NULL`、`status = 'ACTIVE'`、`version` 遞增。

---

### `TC-2P-06`：省略 Request Body 執行綁定（自動導向預設正式區 `s3-test-bucket`）

- **前置條件**：`TC-2P-02` 的 `avatar.png` 已 PUT 至 `s3-temp-bucket`。
- **Request Data**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440002/bind HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：`bucket = "s3-test-bucket"`、`status = "ACTIVE"`、`contentLength = null`。

---

### `TC-2P-07`：指定自訂正式區 Bucket 跨桶綁定

- **前置條件**：已手動建立額外正式桶 `s3-formal-archive`，且待綁定暫存檔已上傳至 `s3-temp-bucket`。
- **Request Data**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440003/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "targetBucket": "s3-formal-archive",
    "contentLength": 51200
  }
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：`bucket = "s3-formal-archive"`、`status = "ACTIVE"`。

---

### `TC-2P-08`：冪等重送驗證（相同正式桶直接回傳；變更正式桶則拒絕）

- **前置條件**：`2p0e8400-e29b-41d4-a716-446655440001` 已於 `TC-2P-05` 綁定完成（`status = ACTIVE`, `bucket = s3-test-bucket`）。
- **Request Data A（重送相同正式桶）**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440001/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "targetBucket": "s3-test-bucket"
  }
  ```
- **預期結果 A**：
  - **HTTP Status**：`200 OK`
  - **驗證重點**：零 S3 `CopyObject`／`DeleteObject` 重複操作，直接回傳既有 `FileBoundResource`。
- **Request Data B（企圖重綁至不同正式桶）**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440001/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-a",
    "targetBucket": "s3-formal-archive"
  }
  ```
- **預期結果 B**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "檔案 [2p0e8400-e29b-41d4-a716-446655440001] 已綁定至正式區 Bucket [s3-test-bucket]，無法重複變更至 [s3-formal-archive]",
      "timestamp": "2026-12-25T14:15:00"
    }
    ```

---

### `TC-2P-09`：租戶防越權檢核（IDOR Defense）

- **前置條件**：檔案 `fileId` 屬於 `tenant-a`。
- **Request Data**（`tenant-b` 企圖綁定 `tenant-a` 之暫存檔）：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440001/bind HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "tenantId": "tenant-b"
  }
  ```
- **預期結果**：
  - **HTTP Status**：`400 Bad Request`
  - **Response Body**：
    ```json
    {
      "code": "INVALID_REQUEST",
      "message": "無權綁定其他租戶的暫存檔案: 2p0e8400-e29b-41d4-a716-446655440001",
      "timestamp": "2026-12-25T14:16:00"
    }
    ```

---

### `TC-2P-10`：異常情境 A（尚未 PUT 暫存檔即呼叫綁定）與查無 `fileId`

- **Request Data A（客戶端取得預簽名 URL 但未 PUT 檔案即呼叫 `/bind`）**：
  ```http
  POST /api/v1/files/2p0e8400-e29b-41d4-a716-446655440099/bind HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果 A**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "暫存區尚未找到對應上傳檔案，無法執行綁定: s3-temp-bucket/default/2026/12/25/2p0e8400-e29b-41d4-a716-446655440099_ghost.pdf",
      "timestamp": "2026-12-25T14:17:00"
    }
    ```
  - **資料庫驗證**：`status` 維持 `PENDING_UPLOAD`（因交易外前置檢核已攔截，不會無謂寫入 `INITIALIZED`）。
- **Request Data B（不存在的 `fileId`）**：
  ```http
  POST /api/v1/files/missing-2p-id/bind HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果 B**：
  - **HTTP Status**：`404 Not Found`
  - **Response Body**：
    ```json
    {
      "code": "FILE_NOT_FOUND",
      "message": "找不到指定的檔案中繼資料: missing-2p-id",
      "timestamp": "2026-12-25T14:17:05"
    }
    ```

---

### `TC-2P-11`：異常情境 B（搬遷失敗標記 `FAILED` 並保留暫存檔）與失敗後重試成功

- **測試步驟**：
  1. **模擬搬遷失敗**：檔案已 PUT 至 `s3-temp-bucket`，但在呼叫 `/bind` 時 S3 跨桶 `CopyObject` 發生逾時或權限異常（或於單元測試 `TwoPhaseFileUploadCommandServiceTest#bindFileMarksFailedOnCopyErrorAndSupportsRetryFromFailed` 驗證）。
  2. **驗證失敗狀態**：
     - API 回傳 `502 STORAGE_ERROR`。
     - H2 `s3_object_metadata` 狀態於獨立短交易更新為 `status = 'FAILED'`。
     - `s3-temp-bucket` 內的暫存檔**保持存在（未被刪除）**，方便維運排查或前端重試。
  3. **模擬重試**：待 S3 恢復正常後，針對同一 `fileId` 再次呼叫 `POST /api/v1/files/{fileId}/bind`。
- **預期重試結果**：
  - **HTTP Status**：`200 OK`
  - **狀態演進**：`FAILED` → `INITIALIZED`（TX1 CAS）→ 跨桶複製並刪除暫存檔 → `ACTIVE`（TX2 CAS）。

---

### `TC-2P-12`：併發重複送出（CAS 防護）與非法狀態阻擋

- **情境 A（併發搶鎖）**：
  - 兩個表單提交請求同時呼叫 `POST /api/v1/files/{fileId}/bind`。
  - 僅一個請求能成功透過資料庫 CAS（`WHERE status IN ('PENDING_UPLOAD', 'FAILED')`）將狀態推進為 `INITIALIZED` 並執行搬遷；另一個併發請求立即收到 `502 STORAGE_ERROR`（`檔案 [...] 目前正由其他請求處理中或狀態已變更，請勿重複提交`），不會觸發重複 `CopyObject`。
- **情境 B（非法狀態，如 `ABORTED`）**：
  - 若針對已中止（`status = ABORTED`）之 `fileId` 呼叫 `/bind`，狀態機 `FileLifecycleStatus.ABORTED.canTransitionTo(INITIALIZED)` 回傳 `false`，直接回傳 `502 STORAGE_ERROR`。

---

## 3. 階段三／四：異常對帳補償與背景垃圾回收驗證

### `TC-2P-13`：異常情境 C（搬遷成功但 DB 更新失敗／逾時卡在 `INITIALIZED`）補償對帳

- **驗證方式**：可於 H2 Console（`http://localhost:8080/h2-console`）手動模擬三種逾時超過 5 分鐘的 `INITIALIZED` 紀錄，觀察排程 `SchedulingConfig`（每 60 秒觸發 `BindFileUseCase.reconcileStaleInitializedFiles()`）自動修復結果：
  ```sql
  -- 模擬逾時 10 分鐘仍卡在 INITIALIZED 的紀錄（假設該物件已手動存在於 s3-test-bucket）
  UPDATE s3_object_metadata
  SET status = 'INITIALIZED',
      target_bucket = 's3-test-bucket',
      updated_at = DATEADD('MINUTE', -10, CURRENT_TIMESTAMP)
  WHERE file_id = '<fileId>';
  ```
- **三種分歧情境預期修復結果**（亦由自動化測試 `TwoPhaseFileUploadCommandServiceTest#reconcileStaleInitializedFilesRepairsAllThreeDivergenceCases` 覆蓋）：

| 分歧情境 | 正式區物件 | 暫存區物件 | 對帳補償動作 | 最終 DB 狀態 |
| :--- | :---: | :---: | :--- | :---: |
| **Case 1：搬遷成功但 DB 斷線** | 存在 | 可能殘留 | 免重複 Copy；Best-Effort 刪除暫存檔；CAS 補寫正式區 `bucket` | **`ACTIVE`** |
| **Case 2：TX1 成功後 Pod 崩潰** | 不存在 | 存在 | 冪等重試 `Copy(Temp -> Formal)` ＋ Best-Effort 刪除暫存檔 | **`ACTIVE`**（重試失敗轉 `FAILED`） |
| **Case 3：暫存檔已過期被 GC 清除** | 不存在 | 不存在 | 記錄 `WARN` 並將狀態轉為失敗 | **`FAILED`** |

---

### `TC-2P-14`：棄單孤兒暫存檔 Lifecycle Policy 自動回收驗證

- **測試步驟**：
  1. 呼叫 `TC-2P-01` 取得暫存預簽名 URL 並透過 `PUT` 上傳檔案至 `s3-temp-bucket`。
  2. **不呼叫 `/bind`**（模擬使用者關閉瀏覽器放棄表單）。
  3. 驗證 `s3-test-bucket`（正式區）完全無此檔案，零孤兒污染。
  4. 確認 `s3-temp-bucket` 已依 [bucket-setup-guide.md](../guide/bucket-setup-guide.md#5-兩段式上傳暫存區s3-temp-bucket與-lifecycle-policy-設定) 套用 24 小時 `Expiration` 與 `AbortIncompleteMultipartUpload` Lifecycle Policy；待過期後儲存引擎將自動清除該暫存檔。

---

## 4. 完整端對端 PowerShell 串測劇本

於本機啟動 MinIO 或 RustFS（並確認已手動建立 `s3-temp-bucket` 與 `s3-test-bucket`）且啟動 `s3-module` 後，可直接執行以下腳本完成兩段式上傳端對端驗收：

```powershell
# 準備測試檔案
"Two-Phase Upload Verification Content" | Out-File -FilePath .\two-phase-demo.txt -Encoding utf8
$fileSize = (Get-Item .\two-phase-demo.txt).Length

# 1. 階段一：申請暫存區（s3-temp-bucket）預簽名 PUT 網址
$stage1 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/staging/presigned-upload" `
  -ContentType "application/json" `
  -Body '{"tenantId":"tenant-e2e","originalFileName":"two-phase-demo.txt","contentType":"text/plain","expiryMinutes":10}'

Write-Host "Stage 1 fileId = $($stage1.fileId), tempBucket = $($stage1.bucket)"

# 2. 階段一直傳：直接 PUT 檔案至 s3-temp-bucket
Invoke-WebRequest -Method Put -Uri $stage1.url -InFile .\two-phase-demo.txt -ContentType "text/plain" | Out-Null

# 3. 階段二：表單送出正式綁定（跨桶搬遷 s3-temp-bucket -> s3-test-bucket）
$bindBody = @{
  tenantId      = "tenant-e2e"
  targetBucket  = "s3-test-bucket"
  contentLength = $fileSize
} | ConvertTo-Json

$stage2 = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/$($stage1.fileId)/bind" `
  -ContentType "application/json" `
  -Body $bindBody

Write-Host "Stage 2 status = $($stage2.status), formalBucket = $($stage2.bucket)"

# 4. 驗證：正式區可直接下載檔案內容
$downloaded = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/files/$($stage1.fileId)/content"
Write-Host "Downloaded content: $downloaded"

# 5. 驗證冪等重送：再次呼叫 /bind 應直接回傳 200 ACTIVE
$idempotent = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/v1/files/$($stage1.fileId)/bind" `
  -ContentType "application/json" `
  -Body $bindBody
Write-Host "Idempotent re-bind status = $($idempotent.status), bucket = $($idempotent.bucket)"
```

### 驗收檢查點
1. 步驟 1 回傳 `bucket = "s3-temp-bucket"`，此時查 `GET /api/v1/files/{fileId}` 顯示 `status = "PENDING_UPLOAD"`。
2. 步驟 3 回傳 `bucket = "s3-test-bucket"` 且 `status = "ACTIVE"`。
3. 於 MinIO / RustFS Console 確認：`s3-test-bucket` 出現該檔案，且 `s3-temp-bucket` 原暫存檔已被自動清除。
4. 步驟 4 成功下載出 `"Two-Phase Upload Verification Content"`，步驟 5 冪等重送亦成功回傳 `ACTIVE`。
