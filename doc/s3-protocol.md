# S3 協議技術說明文件

## 1. 概述

**S3 協議**（Amazon **S**imple **S**torage **S**ervice API）最初由 AWS 為其雲端物件儲存服務所設計，是一套基於 HTTP/HTTPS 的 RESTful API 規範。由於其設計簡潔且生態系龐大，S3 協議如今已成為**物件儲存（Object Storage）的工業事實標準**。

對開發者而言，遵循 S3 協議意味著只要透過標準 SDK 或實作對應 API，就能在不大幅修改業務程式碼的情況下，透過更換 `Endpoint`、`Region` 與憑證，無縫切換各種公有雲或自架儲存後端。

---

## 2. 核心資料模型

與傳統階層式檔案系統（POSIX）不同，S3 本質上是一種**扁平的鍵值對（Key-Value）儲存模型**：

| 概念 | 說明 |
| :--- | :--- |
| **Bucket（儲存桶）** | 最頂層的容器與命名空間，用來隔離不同專案或環境的資料，並作為權限、生命週期、版本控制等政策的套用單位。 |
| **Object（物件）** | 儲存的基本單位，由 **資料本體（Data）** 與 **中繼資料（Metadata）** 組成。物件本身通常是不可變的（Immutable），更新等同於覆寫整個物件。 |
| **Key（鍵值）** | 物件在 Bucket 內的唯一識別路徑（例如 `uploads/2026/12/report.pdf`）。S3 內部並不存在真正的「資料夾」，斜線 `/` 僅為命名慣例，搭配前綴（`prefix`）與分隔符（`delimiter`）來模擬目錄結構。 |
| **Metadata（中繼資料）** | 以 HTTP Header 傳遞，分為**系統中繼資料**（如 `Content-Type`、`Content-Length`、`Last-Modified`）與**自訂中繼資料**（統一以 `x-amz-meta-` 開頭）。 |
| **ETag（Entity Tag）** | 物件內容的雜湊識別碼，常用於快取比對（`If-None-Match`）與傳輸完整性確認。單次上傳通常為內容的 MD5；分片上傳則為各分片 MD5 串接後再做 MD5，並附上 `-<分片數>`。 |

---

## 3. 請求位址風格（Addressing Styles）

S3 協議定義了兩種 URL 定址格式：

1. **Virtual-Hosted-Style（虛擬主機風格，AWS 官方推薦）**
   ```text
   https://{bucket}.{endpoint}/{key}
   範例：https://my-bucket.s3.ap-northeast-1.amazonaws.com/images/logo.png
   ```
2. **Path-Style（路徑風格，常見於內網或自架服務）**
   ```text
   https://{endpoint}/{bucket}/{key}
   範例：http://127.0.0.1:9000/my-bucket/images/logo.png
   ```

> **實務提醒**：自架環境（如 MinIO、LocalStack 或內網無萬用字元 DNS 設定）通常需要強制啟用 `Path-Style`（SDK 中多半為 `forcePathStyle: true`）。

---

## 4. 核心 RESTful HTTP API 操作

S3 操作直接對應標準 HTTP Method，查詢條件透過 Query String 傳遞，控制屬性透過 `x-amz-*` Header 傳遞；結構化回應（清單、分片資訊、錯誤訊息）統一採用 **XML** 格式。

### 4.1 Bucket 操作

| 操作 | HTTP 請求 | 說明 |
| :--- | :--- | :--- |
| **ListBuckets** | `GET /` | 列出當前憑證可見的所有 Bucket |
| **CreateBucket** | `PUT /{bucket}` | 建立新的 Bucket |
| **HeadBucket** | `HEAD /{bucket}` | 檢查 Bucket 是否存在及是否具備存取權限 |
| **DeleteBucket** | `DELETE /{bucket}` | 刪除空 Bucket |

### 4.2 Object 基本操作

| 操作 | HTTP 請求 | 說明 |
| :--- | :--- | :--- |
| **PutObject** | `PUT /{bucket}/{key}` | 上傳或覆寫單一物件（Body 即檔案內容） |
| **GetObject** | `GET /{bucket}/{key}` | 下載物件；支援 `Range: bytes=0-1023` 實現部分讀取或斷點續傳 |
| **HeadObject** | `HEAD /{bucket}/{key}` | 僅取得物件 Metadata（檔案大小、`ETag`、`Content-Type` 等），不回傳本體 |
| **DeleteObject** | `DELETE /{bucket}/{key}` | 刪除單一物件 |
| **DeleteObjects** | `POST /{bucket}?delete` | 透過 XML Body 批次刪除最多 1,000 個物件 |
| **CopyObject** | `PUT /{dest-bucket}/{dest-key}` | 搭配 Header `x-amz-copy-source: /{src-bucket}/{src-key}` 在伺服器端直接複製 |
| **ListObjectsV2** | `GET /{bucket}?list-type=2` | 列出物件；常用參數：`prefix`、`delimiter`、`max-keys`、`continuation-token` |

### 4.3 標準錯誤回應格式

當操作失敗時，伺服器會回傳對應的 HTTP 狀態碼（如 `400`、`403`、`404`、`409`、`500`）與標準 XML 錯誤本體：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<Error>
  <Code>NoSuchKey</Code>
  <Message>The specified key does not exist.</Message>
  <Key>images/not-found.png</Key>
  <RequestId>4442587FB7D0A2F9</RequestId>
</Error>
```

常見錯誤代碼：`NoSuchBucket`、`NoSuchKey`、`AccessDenied`、`SignatureDoesNotMatch`、`RequestTimeTooSkewed`、`EntityTooLarge`。

---

## 5. 身份驗證與授權：AWS Signature Version 4（SigV4）

S3 協議透過 **SigV4** 對每筆請求進行雜湊與簽章驗證，以確保請求來源可信、內容未被竄改，並防止重放攻擊。

### 5.1 憑證組成
* **Access Key ID**：公開識別碼（類似帳號）。
* **Secret Access Key**：私密金鑰（不隨請求明文傳送，僅用於計算簽章）。
* **Session Token**（選用）：臨時憑證（如 STS）使用的 `x-amz-security-token`。

### 5.2 簽章計算步驟
1. **建立 Canonical Request**：將 HTTP Method、URI 路徑、排序後的 Query String、參與簽章的 Header（`SignedHeaders`）與 Payload SHA-256 雜湊（`x-amz-content-sha256`，或串流/不驗證本體時使用 `UNSIGNED-PAYLOAD`）組合成標準字串。
2. **建立 String to Sign**：包含演算法名稱（`AWS4-HMAC-SHA256`）、UTC 時間戳（`x-amz-date`）、憑證範圍（`<date>/<region>/s3/aws4_request`）以及 Canonical Request 的 SHA-256。
3. **推導 Signing Key**：依序對日期、Region、服務名（`s3`）與 `aws4_request` 進行多層 HMAC-SHA256 衍生。
4. **產生簽章並寫入請求**：將計算結果放入 `Authorization` Header：
   ```http
   Authorization: AWS4-HMAC-SHA256 Credential=AKIA.../20261224/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=<hex-signature>
   ```

### 5.3 Presigned URL（預簽名連結）
將 SigV4 簽章資訊與有效秒數（`X-Amz-Expires`）直接編碼進 URL Query String 中，即可產生具備時效性的存取連結：
* **常見用途**：讓瀏覽器或 App 前端**直接上傳／下載檔案**，不需將私鑰暴露給客戶端，也能減少應用程式伺服器的流量與頻寬負擔。

---

## 6. 大檔案傳輸：分片上傳（Multipart Upload）

單次 `PutObject` 通常有大小上限（AWS S3 為 5 GB），且網路中斷時必須重傳。針對較大檔案（實務上通常建議 > 100 MB），S3 提供三階段的分片上傳協議：

```text
1. 初始化：POST /{bucket}/{key}?uploads
   └─> 伺服器回傳 UploadId

2. 並行上傳各分片：PUT /{bucket}/{key}?partNumber={N}&uploadId={UploadId}
   └─> 每個分片回傳各自的 ETag（PartNumber 範圍：1 ~ 10000）

3a. 完成合併：POST /{bucket}/{key}?uploadId={UploadId}
   └─> 送出所有 (PartNumber, ETag) 清單 XML，伺服器組合成完整物件

3b. 取消清理（若中途放棄）：DELETE /{bucket}/{key}?uploadId={UploadId}
   └─> 釋放伺服器已暫存的分片空間
```

**實務限制與建議**：
* 除最後一個分片外，每個分片大小不得小於 **5 MB**。
* 建議搭配 Lifecycle 規則自動清除超過一定天數的未完成分片，避免產生隱形儲存空間浪費。

---

## 7. 常見進階能力

* **Versioning（版本控制）**：為同一個 Key 保留多個歷史版本（透過 `VersionId` 區分），刪除操作會寫入 Delete Marker 而非立即抹除舊版。
* **Lifecycle（生命週期管理）**：依前綴或標籤設定規則，自動將舊物件轉移至低頻／歸檔儲存層，或於到期後自動刪除。
* **權限控管（Bucket Policy / ACL / CORS）**：透過 JSON 策略精細控制存取來源與動作；若前端需跨網域直傳，需在 Bucket 設定 CORS 規則。
* **資料完整性與一致性**：支援在請求中附加 `Content-MD5` 或 `x-amz-checksum-sha256` / `crc32` 進行端對端校驗；現代 S3 服務對新寫入與覆寫均提供**讀寫強一致性（Read-after-Write Consistency）**。

---

## 8. 生態系相容性與開發注意事項

### 8.1 常見支援 S3 協議的儲存服務
* **公有雲**：AWS S3、Cloudflare R2、Google Cloud Storage（Interop 模式）、阿里雲 OSS、騰訊雲 COS、Backblaze B2、DigitalOcean Spaces。
* **開源 / 自架**：MinIO、Ceph RGW、SeaweedFS、Garage、RustFS、LocalStack（測試用）。

### 8.2 開發與整合常見注意事項
1. **時間同步（Clock Skew）**：SigV4 允許的客戶端與伺服器時間差通常在 ±15 分鐘內，超過會回傳 `RequestTimeTooSkewed`。
2. **URL Encoding 差異**：SigV4 對路徑與查詢參數的 Percent-Encoding 規則相當嚴格（需遵循 RFC 3986，且對 Key 中的 `/` 與空白字元處理不同），自行實作簽章時需特別留意。
3. **ETag 不可一概當作檔案 MD5**：若物件是經由 Multipart Upload 或啟用特定加密（如 SSE-KMS）寫入，其 `ETag` 不等於原始檔案的 MD5。
4. **相容服務的行為差異**：部分非 AWS 實作對 `Region` 欄位有預設值要求（如 `us-east-1` 或 `auto`），且對進階功能（如 Object Lock、Select、部分 Checksum Header）的支援度不一，串接前需確認目標服務的相容清單。
