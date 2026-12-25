# 分冊一：單檔存取與管理 API 測試情境（`FileStorageController`）

> **所屬端點**：`POST /api/v1/files`、`POST /api/v1/files/default`、`GET /api/v1/files/{fileId}`、`GET /api/v1/files/{fileId}/content`、`GET /api/v1/files`、`POST /api/v1/files/{fileId}/clone`、`DELETE /api/v1/files/{fileId}`  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)（必建 `s3-test-bucket`；跨桶複製 `TC-OBJ-27` 選建 `s3-clone-bucket`；`not-created-bucket` **請勿建立**）  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 1. 單檔直接上傳：`POST /api/v1/files`

### `TC-OBJ-01`：正常上傳單一檔案（明確指定 `tenantId` 與 `bucket`）

- **Gherkin**：
  - **Given** RustFS／MinIO 已手動建立 `s3-test-bucket` 且服務連線正常
  - **When** 以 `multipart/form-data` 上傳 `report.md` 並指定 `tenantId=tenant-a`、`bucket=s3-test-bucket`
  - **Then** 回傳 `201 Created`，檔案寫入 S3（`Content-Type: text/markdown; charset=utf-8`）且 H2 寫入 `ACTIVE` 中繼資料
- **Request Data**（`Content-Type: multipart/form-data`）：
  ```http
  POST /api/v1/files?tenantId=tenant-a&bucket=s3-test-bucket HTTP/1.1
  Host: localhost:8080
  Content-Type: multipart/form-data; boundary=----FormBoundary

  ------FormBoundary
  Content-Disposition: form-data; name="file"; filename="report.md"
  Content-Type: text/markdown

  # 測試報告
  ------FormBoundary--
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "550e8400-e29b-41d4-a716-446655440000",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/550e8400-e29b-41d4-a716-446655440000_report.md",
      "originalFileName": "report.md",
      "contentType": "text/markdown",
      "contentLength": 14,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:00:00"
    }
    ```
  - **資料與儲存驗證**：S3 `HEAD /s3-test-bucket/{objectKey}` 回傳 `Content-Type: text/markdown; charset=utf-8`；H2 `s3_object_metadata` 新增 1 筆 `status = 'ACTIVE'`。

---

### `TC-OBJ-02`：單桶微服務專用上傳 API（`POST /api/v1/files/default`，固定 Bucket 並支援傳入參數）

- **適用情境**：僅使用單一 Bucket 的微服務（API 不開放動態指定 `bucket`，由後端 Application Service 固定寫入 `s3.default-bucket` 即 `s3-test-bucket`，但仍開放傳入 `tenantId` 等業務參數進行路徑隔離；未傳 `tenantId` 時預設為 `default`）。
- **Gherkin**：
  - **Given** Profile 設定檔已定義 `s3.default-bucket=s3-test-bucket`（由 Application Service 注入）且該 Bucket 已手動建立
  - **When** 僅傳入 `tenantId=tenant-a` 與 `file=notes.txt`（不傳 `bucket`）呼叫 `POST /api/v1/files/default`
  - **Then** 回傳 `201 Created`，保留呼叫端傳入之 `tenantId="tenant-a"` 並固定上傳至 `bucket="s3-test-bucket"`，保存 `ACTIVE` 中繼資料
- **Request Data**：
  ```http
  POST /api/v1/files/default?tenantId=tenant-a HTTP/1.1
  Host: localhost:8080
  Content-Type: multipart/form-data; boundary=----FormBoundary

  ------FormBoundary
  Content-Disposition: form-data; name="file"; filename="notes.txt"
  Content-Type: text/plain

  hello world
  ------FormBoundary--
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "660e8400-e29b-41d4-a716-446655440001",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/660e8400-e29b-41d4-a716-446655440001_notes.txt",
      "originalFileName": "notes.txt",
      "contentType": "text/plain",
      "contentLength": 11,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:01:00"
    }
    ```
  - **補充驗證**：
    - 若省略 `tenantId`（僅呼叫 `POST /api/v1/files/default`），`tenantId` 自動套用 `"default"`、`bucket` 仍固定為 `"s3-test-bucket"`。
    - 即使呼叫端額外於 Query String 夾帶 `bucket=other-bucket`，本端點亦不接收該參數，強制固定寫入 `s3-test-bucket`。
    - 若 `s3-test-bucket` 尚未於 RustFS／MinIO 手動建立，則回傳 `502 Bad Gateway`（`code = "STORAGE_ERROR"`，提示請先手動建立 `s3-test-bucket`）。

---

### `TC-OBJ-03`：檔名含路徑穿越與特殊字元之安全消毒

- **Gherkin**：
  - **Given** 上傳檔案原檔名為 `../../秘密 報告(v1).pdf`
  - **When** 呼叫 `POST /api/v1/files?tenantId=tenant-a&bucket=s3-test-bucket`
  - **Then** 回傳 `201 Created`，`objectKey` 僅保留消毒後純檔名，不含 `..` 或額外路徑層級
- **Request Data**：
  ```http
  POST /api/v1/files?tenantId=tenant-a&bucket=s3-test-bucket HTTP/1.1
  Host: localhost:8080
  Content-Type: multipart/form-data; boundary=----FormBoundary

  ------FormBoundary
  Content-Disposition: form-data; name="file"; filename="../../秘密 報告(v1).pdf"
  Content-Type: application/pdf

  %PDF-1.7 mock content
  ------FormBoundary--
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "770e8400-e29b-41d4-a716-446655440002",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/770e8400-e29b-41d4-a716-446655440002_秘密_報告_v1_.pdf",
      "originalFileName": "../../秘密 報告(v1).pdf",
      "contentType": "application/pdf",
      "contentLength": 21,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:02:00"
    }
    ```

---

### `TC-OBJ-04`：上傳空檔案（0 bytes）或目標 Bucket 尚未手動建立

- **Gherkin**：
  - **Given** 情境 A 上傳 0 位元組檔案 `empty.txt`；情境 B 指定不存在的 `bucket=not-created-bucket`
  - **When** 呼叫 `POST /api/v1/files`
  - **Then** 皆回傳 `502 Bad Gateway`（`STORAGE_ERROR`），不應自動建桶或於 H2 寫入無效紀錄
- **Request Data A（空檔案）**：
  ```http
  POST /api/v1/files?bucket=s3-test-bucket HTTP/1.1
  Host: localhost:8080
  Content-Type: multipart/form-data; boundary=----FormBoundary

  ------FormBoundary
  Content-Disposition: form-data; name="file"; filename="empty.txt"
  Content-Type: text/plain

  ------FormBoundary--
  ```
- **預期結果 A**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "上傳檔案不可為空",
      "timestamp": "2026-12-25T12:03:00"
    }
    ```
- **Request Data B（Bucket 尚未手動建立）**：
  ```http
  POST /api/v1/files?bucket=not-created-bucket HTTP/1.1
  Host: localhost:8080
  Content-Type: multipart/form-data; boundary=----FormBoundary

  ------FormBoundary
  Content-Disposition: form-data; name="file"; filename="notes.txt"
  Content-Type: text/plain

  hello
  ------FormBoundary--
  ```
- **預期結果 B**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "目標 Bucket 不存在，請先於物件儲存服務手動建立: not-created-bucket",
      "timestamp": "2026-12-25T12:03:05"
    }
    ```

---

## 2. 查詢檔案中繼資料：`GET /api/v1/files/{fileId}`

### `TC-OBJ-05`：查詢已存在的檔案中繼資料

- **Request Data**：
  ```http
  GET /api/v1/files/550e8400-e29b-41d4-a716-446655440000 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：
    ```json
    {
      "fileId": "550e8400-e29b-41d4-a716-446655440000",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/550e8400-e29b-41d4-a716-446655440000_report.md",
      "originalFileName": "report.md",
      "contentType": "text/markdown",
      "contentLength": 14,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:00:00",
      "updatedAt": "2026-12-25T12:00:00"
    }
    ```

---

### `TC-OBJ-06`：查詢不存在的 `fileId`

- **Request Data**：
  ```http
  GET /api/v1/files/non-existent-id HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`404 Not Found`
  - **Response Body**：
    ```json
    {
      "code": "FILE_NOT_FOUND",
      "message": "找不到指定的檔案中繼資料: non-existent-id",
      "timestamp": "2026-12-25T12:04:00"
    }
    ```

---

## 3. 串流下載或預覽檔案內容：`GET /api/v1/files/{fileId}/content`

### `TC-OBJ-07`：附件下載模式（預設 `download=true`）與中文檔名 RFC 5987 編碼

- **前置條件**：存在 `fileId = f-zh`，`originalFileName = "測試 檔案.txt"`，`contentType = "text/plain"`，內容 `"hello"`（5 bytes）。
- **Request Data**：
  ```http
  GET /api/v1/files/f-zh/content HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Headers**：
    ```http
    Content-Disposition: attachment; filename*=UTF-8''%E6%B8%AC%E8%A9%A6%20%E6%AA%94%E6%A1%88.txt
    Content-Type: text/plain
    Content-Length: 5
    ```
  - **Response Body**（Raw Bytes）：`hello`

---

### `TC-OBJ-08`：瀏覽器內預覽模式（`download=false`）

- **前置條件**：存在 `fileId = f-pdf`，`originalFileName = "spec.pdf"`，`contentType = "application/pdf"`。
- **Request Data**：
  ```http
  GET /api/v1/files/f-pdf/content?download=false HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Headers**：
    ```http
    Content-Disposition: inline; filename*=UTF-8''spec.pdf
    Content-Type: application/pdf
    ```
  - **Response Body**：PDF 原始二進位位元組流。
- **實測方式與工具限制說明**：
  - **如何驗證畫面預覽**：請直接將完整網址（如 `http://localhost:8080/api/v1/files/{fileId}/content?download=false`）貼到 **Chrome / Edge 新分頁網址列**開啟，瀏覽器收到 `Content-Disposition: inline` 與 `Content-Type: application/pdf` 即會觸發內建 PDF 閱讀器直接預覽。
  - **Swagger UI（OpenAPI）限制**：Swagger UI 底層以 JavaScript `fetch()` 呼叫 API 且不內建 PDF 閱讀器，因此在 Swagger UI 直接點選 Execute 執行 PDF 預覽時，Response Body 會顯示 `Unrecognized response type; displaying content as text.`（印出原始 PDF 位元組內容），**此為 Swagger UI 工具限制，並非後端 API 異常**（圖片如 `.png`／`.jpg` 與純文字 `.txt`／`.md` 可於 Swagger UI 內直接顯示）。
  - **不支援原生預覽之格式**：`.docx`、`.xlsx`、`.pptx` 等 Office 文件瀏覽器本身無內建渲染引擎，即使加上 `download=false` 並直接開新分頁，瀏覽器仍會轉為下載（實務上須轉檔為 PDF 或交由前端預覽套件渲染）。

---

### `TC-OBJ-09`：下載不存在的 `fileId`

- **Request Data**：
  ```http
  GET /api/v1/files/missing-id/content HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`404 Not Found`
  - **Response Body**：
    ```json
    {
      "code": "FILE_NOT_FOUND",
      "message": "找不到指定的檔案中繼資料: missing-id",
      "timestamp": "2026-12-25T12:05:00"
    }
    ```

---

### `TC-OBJ-10`：資料庫有紀錄但 S3 實體物件已遺失

- **前置條件**：H2 存在 `fileId = f-orphan`（位於 `s3-test-bucket`），但 S3 實際物件已被外部刪除。
- **Request Data**：
  ```http
  GET /api/v1/files/f-orphan/content HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "下載檔案失敗: s3-test-bucket/tenant-a/2026/12/25/f-orphan_missing.txt",
      "timestamp": "2026-12-25T12:06:00"
    }
    ```

---

## 4. 分頁列舉檔案鍵值：`GET /api/v1/files`

### `TC-OBJ-11`：依前綴與 `maxKeys` 查詢第一頁（含目錄標記過濾）

- **前置條件**：`s3-test-bucket` 在前綴 `docs/` 下包含 `docs/`（0 bytes 目錄標記）、`docs/a.md`、`docs/b.md`、`docs/c.md`。
- **Request Data**：
  ```http
  GET /api/v1/files?bucket=s3-test-bucket&prefix=docs/&maxKeys=2 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：
    ```json
    {
      "fileKeys": [
        "docs/a.md",
        "docs/b.md"
      ],
      "lastKey": "docs/b.md",
      "hasMore": true
    }
    ```

---

### `TC-OBJ-12`：帶入 `startAfter` 游標翻頁至末頁（省略 `bucket` 亦自動使用 `s3-test-bucket`）

> **名詞定義：`startAfter` 游標分頁（Cursor-based Pagination）**
> - **定義**：對應 S3 `ListObjectsV2` 的 `StartAfter` 參數。S3 會將物件鍵值依 **UTF-8 字典序（Lexicographical Order）**由小到大排列；指定 `startAfter` 表示「**只回傳字典序嚴格排在該鍵值之後的物件（不包含 `startAfter` 本身）**」。
> - **翻頁操作方式**：第 1 頁不傳 `startAfter`；若回應的 `hasMore = true`，下一頁直接將上一頁回應的 **`lastKey`（完整 S3 Object Key）原樣帶入 `startAfter`**，持續翻頁直到 `hasMore = false`（代表已達末頁）。
> - **與傳統頁碼（`page / offset`）差異**：`startAfter` 傳入的是「完整物件鍵值字串（如 `docs/b.md`）」而非頁碼數字；無深分頁效能衰退問題，適合海量物件列舉。

- **Request Data**：
  ```http
  GET /api/v1/files?prefix=docs/&startAfter=docs/b.md&maxKeys=10 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`200 OK`
  - **Response Body**：
    ```json
    {
      "fileKeys": [
        "docs/c.md"
      ],
      "lastKey": "docs/c.md",
      "hasMore": false
    }
    ```

---

### `TC-OBJ-13`：不合法分頁筆數（`maxKeys <= 0`）

- **Request Data**：
  ```http
  GET /api/v1/files?bucket=s3-test-bucket&maxKeys=0 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`502 Bad Gateway`
  - **Response Body**：
    ```json
    {
      "code": "STORAGE_ERROR",
      "message": "分頁參數 maxKeys 必須大於 0",
      "timestamp": "2026-12-25T12:07:00"
    }
    ```

---

## 5. 複製檔案：`POST /api/v1/files/{fileId}/clone`

### `TC-OBJ-26`：不帶 Request Body（或空 JSON `{}`）於同 Bucket／同租戶複製

- **前置條件**：存在來源檔案 `fileId = 550e8400-e29b-41d4-a716-446655440000`（`tenant-a`、`s3-test-bucket`、`report.md`）。
- **Request Data**（以下兩種寫法等效，皆全數沿用來源檔案的租戶、Bucket 與檔名）：
  - **寫法 A（完全省略 Body，適用 `curl`）**：
    ```http
    POST /api/v1/files/550e8400-e29b-41d4-a716-446655440000/clone HTTP/1.1
    Host: localhost:8080
    ```
  - **寫法 B（傳入空 JSON `{}`，適用 Swagger UI / Postman）**：
    ```http
    POST /api/v1/files/550e8400-e29b-41d4-a716-446655440000/clone HTTP/1.1
    Host: localhost:8080
    Content-Type: application/json

    {}
    ```
    > 若於 Swagger UI 測試，請將預設帶出的範例欄位清空改為 `{}`（或將 `targetTenantId`、`targetBucket`、`targetFileName` 設為 `null`），即會沿用來源檔案設定。
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "880e8400-e29b-41d4-a716-446655440003",
      "tenantId": "tenant-a",
      "bucket": "s3-test-bucket",
      "objectKey": "tenant-a/2026/12/25/880e8400-e29b-41d4-a716-446655440003_report.md",
      "originalFileName": "report.md",
      "contentType": "text/markdown",
      "contentLength": 14,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:08:00"
    }
    ```

---

### `TC-OBJ-27`：跨 Bucket、跨租戶並重新命名複製

- **前置條件**：目標 `s3-clone-bucket` 已於儲存服務手動建立（若尚未建立則回傳 `502 STORAGE_ERROR`）。
- **Request Data**：
  ```http
  POST /api/v1/files/550e8400-e29b-41d4-a716-446655440000/clone HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "targetTenantId": "tenant-b",
    "targetBucket": "s3-clone-bucket",
    "targetFileName": "report-2026-archived.md"
  }
  ```
- **預期結果**：
  - **HTTP Status**：`201 Created`
  - **Response Body**：
    ```json
    {
      "fileId": "990e8400-e29b-41d4-a716-446655440004",
      "tenantId": "tenant-b",
      "bucket": "s3-clone-bucket",
      "objectKey": "tenant-b/2026/12/25/990e8400-e29b-41d4-a716-446655440004_report-2026-archived.md",
      "originalFileName": "report-2026-archived.md",
      "contentType": "text/markdown",
      "contentLength": 14,
      "status": "ACTIVE",
      "createdAt": "2026-12-25T12:09:00"
    }
    ```

---

### `TC-OBJ-28`：複製不存在的來源檔案

- **Request Data**：
  ```http
  POST /api/v1/files/missing-src/clone HTTP/1.1
  Host: localhost:8080
  Content-Type: application/json

  {
    "targetFileName": "copy.md"
  }
  ```
- **預期結果**：
  - **HTTP Status**：`404 Not Found`
  - **Response Body**：
    ```json
    {
      "code": "FILE_NOT_FOUND",
      "message": "找不到指定的檔案中繼資料: missing-src",
      "timestamp": "2026-12-25T12:10:00"
    }
    ```

---

## 6. 刪除檔案：`DELETE /api/v1/files/{fileId}`

### `TC-OBJ-29`：正常刪除檔案與中繼資料

- **Request Data**：
  ```http
  DELETE /api/v1/files/550e8400-e29b-41d4-a716-446655440000 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`204 No Content`
  - **Response Body**：*(空)*
  - **後續驗證**：`GET /api/v1/files/550e8400-e29b-41d4-a716-446655440000` 回傳 `404 Not Found`，且 S3 該物件已被刪除。

---

### `TC-OBJ-30`：重複刪除或刪除不存在的 `fileId`

- **Request Data**：
  ```http
  DELETE /api/v1/files/550e8400-e29b-41d4-a716-446655440000 HTTP/1.1
  Host: localhost:8080
  ```
- **預期結果**：
  - **HTTP Status**：`404 Not Found`
  - **Response Body**：
    ```json
    {
      "code": "FILE_NOT_FOUND",
      "message": "找不到指定的檔案中繼資料: 550e8400-e29b-41d4-a716-446655440000",
      "timestamp": "2026-12-25T12:11:00"
    }
    ```
