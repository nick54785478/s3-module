# 分冊四：端對端整合驗收劇本（搭配真實 MinIO / RustFS / AWS S3）

> **適用對象**：本機啟動 `.\mvnw.cmd spring-boot:run` 並連接 MinIO、RustFS 或 AWS S3 時之實測驗收  
> **測試前準備**：請先完成 [測試前必做準備清單](00-api-test-scenarios.md#1-測試前必做準備pre-test-checklist)（必建 `s3-test-bucket`；若同時驗收分冊五請一併建立 `s3-temp-bucket`）  
> **返回總覽**：[00-api-test-scenarios.md](00-api-test-scenarios.md)

---

## 文件定位與適用時機

與分冊一～三（著重單支 API 細項與異常情境）不同，本文件是系統的 **端對端總驗收劇本（E2E / Smoke Test）**，將最核心的三條業務主幹濃縮為完整閉環，一次驗證 **Spring Boot ↔ 真實 S3 儲存服務 ↔ H2 資料庫** 三方整合、SHA-256 位元組無損與中文編碼相容性。

**建議執行時機**：切換底層 S3 供應商（MinIO ↔ RustFS ↔ AWS S3 / R2）、升級 Spring Boot／AWS SDK 版本或部署新環境後的快速回歸驗收。

| 劇本編號 | 驗證閉環 | 重點驗收項目 |
| :--- | :--- | :--- |
| **`TC-E2E-01`** | 單檔上傳 → 查詢 → 下載 → 複製 → 刪除 → 確認 404 | 位元組 SHA-256 一致性、刪除後 DB 與 S3 同步清除 |
| **`TC-E2E-02`** | 預簽名 PUT → 未傳確認被擋 → 直傳 → 確認 → 中文預覽 | 無 Checksum `400` 衝突、中文檔名與 `charset=utf-8` 預覽不亂碼 |
| **`TC-E2E-03`** | 12 MB 兩片切分 → 初始化 → 直傳 → 亂序合併 → 下載比對 | ETag 自動排序、合併後 SHA-256 100% 一致、H2 雙表狀態與防重操 |

---

## `TC-E2E-01`：單檔完整 CRUD 生命週期

### 步驟與 Request Data

1. **上傳檔案**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/files?tenantId=qa&bucket=s3-test-bucket" \
     -F "file=@sample.md;type=text/markdown"
   ```
   - **預期結果**：`201 Created`，記錄回傳之 `fileId`（設為 `$FILE_ID`），`status = "ACTIVE"`。

2. **查詢中繼資料**：
   ```bash
   curl -s "http://localhost:8080/api/v1/files/${FILE_ID}"
   ```
   - **預期結果**：`200 OK`，回傳 `fileId`、`objectKey`、`contentLength` 與 `status = "ACTIVE"`。

3. **串流下載並比對位元組**：
   ```bash
   curl -s -D - "http://localhost:8080/api/v1/files/${FILE_ID}/content" -o downloaded.md
   ```
   - **預期結果**：`200 OK`，Header 含 `Content-Disposition: attachment; filename*=UTF-8''sample.md`，`downloaded.md` 與 `sample.md` SHA-256 完全一致。

4. **複製物件**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/files/${FILE_ID}/clone" \
     -H "Content-Type: application/json" \
     -d '{"targetFileName":"sample-copy.md"}'
   ```
   - **預期結果**：`201 Created`，取得新 `fileId`（設為 `$CLONED_ID`）且 `$CLONED_ID != $FILE_ID`。

5. **刪除原始與複製物件**：
   ```bash
   curl -i -X DELETE "http://localhost:8080/api/v1/files/${FILE_ID}"
   curl -i -X DELETE "http://localhost:8080/api/v1/files/${CLONED_ID}"
   curl -i "http://localhost:8080/api/v1/files/${FILE_ID}"
   ```
   - **預期結果**：兩次 `DELETE` 皆回傳 `204 No Content`；最後一次 `GET` 回傳 `404 Not Found`（`FILE_NOT_FOUND`）。

---

## `TC-E2E-02`：前端預簽名直傳與中文預覽閉環

### 步驟與 Request Data

1. **申請預簽名 PUT 網址**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/files/presigned-upload" \
     -H "Content-Type: application/json" \
     -d '{
       "tenantId": "qa",
       "bucket": "s3-test-bucket",
       "originalFileName": "中文說明.md",
       "contentType": "text/markdown",
       "expiryMinutes": 10
     }'
   ```
   - **預期結果**：`201 Created`，取得 `$FILE_ID` 與 `$PUT_URL`；H2 查得 `status = 'PENDING_UPLOAD'`。

2. **未上傳前先嘗試確認（負向驗證）**：
   ```bash
   curl -i -X POST "http://localhost:8080/api/v1/files/${FILE_ID}/confirm"
   ```
   - **預期結果**：`502 Bad Gateway`（`code = "STORAGE_ERROR"`，提示 S3 尚未找到對應物件）。

3. **模擬前端直傳至 S3（無須任何金鑰）**：
   ```bash
   curl -i -X PUT --upload-file "中文說明.md" "${PUT_URL}"
   ```
   - **預期結果**：S3（MinIO / RustFS / AWS）直接回傳 `200 OK` 並帶 `ETag` Header（驗證無 Checksum 400 錯誤）。

4. **確認上傳完成**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/files/${FILE_ID}/confirm" \
     -H "Content-Type: application/json" \
     -d '{"contentLength": 128}'
   ```
   - **預期結果**：`200 OK`，`status = "ACTIVE"`、`contentLength = 128`。

5. **申請瀏覽器預覽預簽名 GET 網址並驗證 Header**：
   ```bash
   curl -s "http://localhost:8080/api/v1/files/${FILE_ID}/presigned-url?download=false&expiryMinutes=5"
   # 取得回應中的 url 作為 $PREVIEW_URL 後：
   curl -i "${PREVIEW_URL}"
   ```
   - **預期結果**：回傳 `200 OK`，`Content-Type` 含 `text/markdown; charset=utf-8`，`Content-Disposition` 含 `inline`，中文內容正常顯示無亂碼。

---

## `TC-E2E-03`：大檔案分段上傳完整閉環（12 MB 兩片切分）

### 準備測試檔（PowerShell / Bash）
> S3 協議規定除最後一片外，每片大小須 **≥ 5 MB**，因此以 6 MB + 6 MB 兩片實測。

```bash
# 產生 12 MB 隨機檔並切分為 part1.bin (6MB) 與 part2.bin (6MB)
dd if=/dev/urandom of=big-12m.bin bs=1M count=12
dd if=big-12m.bin of=part1.bin bs=1M count=6
dd if=big-12m.bin of=part2.bin bs=1M skip=6 count=6
sha256sum big-12m.bin
```

### 步驟與 Request Data

1. **初始化分段上傳**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/multipart-uploads" \
     -H "Content-Type: application/json" \
     -d '{
       "tenantId": "qa",
       "bucket": "s3-test-bucket",
       "originalFileName": "big-12m.bin",
       "contentType": "application/octet-stream"
     }'
   ```
   - **預期結果**：`201 Created`，取得 `$UPLOAD_ID` 與 `$FILE_ID`，`status = "INITIATED"`。

2. **分別取得 Part 1 與 Part 2 預簽名上傳網址**：
   ```bash
   curl -s "http://localhost:8080/api/v1/multipart-uploads/${UPLOAD_ID}/parts/1/presigned-url?expiryMinutes=15"
   curl -s "http://localhost:8080/api/v1/multipart-uploads/${UPLOAD_ID}/parts/2/presigned-url?expiryMinutes=15"
   ```
   - **預期結果**：皆回傳 `200 OK`，取得 `$PART1_URL` 與 `$PART2_URL`。

3. **直傳兩片分片並從回應 Header 紀錄 `ETag`**：
   ```bash
   curl -i -X PUT --data-binary @part1.bin "${PART1_URL}"
   curl -i -X PUT --data-binary @part2.bin "${PART2_URL}"
   ```
   - **預期結果**：兩次皆回傳 `200 OK`，分別取得 `ETag`（例如 `"etag1"` 與 `"etag2"`）。

4. **呼叫合併完成（刻意以 2 → 1 順序送出驗證後端自動排序）**：
   ```bash
   curl -s -X POST "http://localhost:8080/api/v1/multipart-uploads/${UPLOAD_ID}/complete" \
     -H "Content-Type: application/json" \
     -d '{
       "partETags": {
         "2": "\"etag2\"",
         "1": "\"etag1\""
       },
       "contentLength": 12582912
     }'
   ```
   - **預期結果**：`200 OK`，`status = "COMPLETED"`。

5. **下載合併結果並比對 SHA-256**：
   ```bash
   curl -s "http://localhost:8080/api/v1/files/${FILE_ID}/content" -o merged-12m.bin
   sha256sum merged-12m.bin
   ```
   - **預期結果**：`merged-12m.bin` 與原始 `big-12m.bin` 的 SHA-256 **100% 相同**。

6. **驗證 H2 資料表最終狀態（於 `/h2-console` 執行）**：
   ```sql
   SELECT file_id, status, content_length FROM s3_object_metadata WHERE file_id = '<FILE_ID>';
   SELECT upload_id, status FROM s3_multipart_upload_session WHERE upload_id = '<UPLOAD_ID>';
   ```
   - **預期結果**：`s3_object_metadata.status = 'ACTIVE'`、`content_length = 12582912`；`s3_multipart_upload_session.status = 'COMPLETED'`。

7. **驗證已完成工作階段不可再操作**：
   ```bash
   curl -i -X DELETE "http://localhost:8080/api/v1/multipart-uploads/${UPLOAD_ID}"
   ```
   - **預期結果**：`502 Bad Gateway`（`code = "STORAGE_ERROR"`，提示目前狀態為 `COMPLETED`）。
