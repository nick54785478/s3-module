# 預簽名直傳與下載架構設計文件（Pre-signed URL / Valet Key Pattern）

> **適用專案**：`s3-module`（基於 Spring Boot 4.2 + AWS SDK for Java v2 之泛 S3 協議物件儲存服務）  
> **相關端點**：`POST /api/v1/files/presigned-upload`、`POST /api/v1/files/{fileId}/confirm`、`GET /api/v1/files/{fileId}/presigned-url`  
> **測試劇本**：[02-presigned-url-scenarios.md](../testing/02-presigned-url-scenarios.md)

---

## 1. 核心設計理念：控制面與資料面分離（Valet Key Pattern）

在實作檔案上傳與下載時，最常見的疑問是：**「如果檔案本體不經過我們的 Application，而是由前端直接 `PUT`／`GET` 給 MinIO 或 RustFS，那我們的 API 流程到底在做什麼？」**

答案在於雲端分散式系統的經典架構原則——**將「控制面（Control Plane）」與「資料面（Data Plane）」徹底分離**，亦即 **代客泊車鑰匙模式（Valet Key Pattern）**：

- **控制面（走 Spring Boot `:8080`）**：處理輕量但高價值的業務與安全控制——身分權限檢核、決定儲存位置、安全路徑消毒、簽發限時單次通行證、維護資料庫中繼資料與驗收狀態。
- **資料面（直連 S3 / MinIO / RustFS `:9000`）**：處理笨重且耗資源的檔案位元組傳輸——讓專門為高併發 I/O 打造的物件儲存引擎直接承接大流量，**讓應用程式伺服器的頻寬、執行緒與記憶體消耗趨近於零**。

```mermaid
flowchart LR
    Client["前端 / 客戶端 (Browser / App / Postman)"]
    App["s3-module Application (:8080) - 控制面"]
    DB["關聯式資料庫 (H2 / RDBMS)"]
    S3["S3 物件儲存 (MinIO / RustFS / AWS S3 :9000) - 資料面"]

    Client -->|"1. 請求通行證 & 3. 確認入帳 (輕量 JSON)"| App
    App -->|"讀寫中繼資料 (PENDING_UPLOAD -> ACTIVE)"| DB
    App -.->|"離線 SigV4 簽章 (僅查 Bucket / HeadObject)"| S3
    Client ==>|"2. 檔案本體直傳 PUT / 4. 直連下載預覽 GET (大流量直連)"| S3
```

> **生活比喻**：把 Spring Boot 想成**飯店櫃檯**，MinIO / RustFS 想成**地下停車場**。櫃檯負責核對證件、分配停車格、登記房號並發給一張 10 分鐘有效的車道感應卡（Pre-signed URL）；車子（大檔案）則直接走車道開進停車場，絕不會把車開進飯店大廳裡再請櫃檯人員搬下去。

---

## 2. 三種檔案傳輸架構對比

| 比較維度 | 方案一：後端代傳<br>（`POST /api/v1/files`） | 方案二：前端直接持金鑰連 S3<br>（反模式，嚴禁使用） | 方案三：預簽名直傳<br>（Valet Key Pattern） |
| :--- | :--- | :--- | :--- |
| **資料流量路徑** | 前端 → Spring Boot → S3（雙倍頻寬） | 前端 → S3 | 前端 → S3（單次直連，不佔後端頻寬） |
| **後端伺服器負載** | 高（大檔併發易撐爆執行緒與暫存碟） | 低 | **極低**（僅處理輕量 JSON 與離線運算） |
| **金鑰與存取安全性** | 高（金鑰鎖在後端） | **極低**（開 F12 即外洩全桶刪除權限） | **高**（金鑰鎖在後端，僅發限時單檔權限） |
| **路徑規範與 DB 帳本** | 完整納管 | 失控（易被覆蓋且 DB 無紀錄） | **完整納管**（後端固化 Key 並透過 `/confirm` 驗收） |
| **最佳適用場景** | 小檔案、內部微服務點對點傳檔 | 無（僅限完全公開無安全要求之靜態資源） | **前端直傳、中高併發、中大型檔案、雲端原生架構** |

---

## 3. 本系統 Application API 扮演的三大核心職責

即使檔案位元組本身不流經 Spring Boot，我們的 API 仍承擔三項**絕對無法下放給前端**的關鍵職責：

1. **門禁管制與最小權限授權（`POST /api/v1/files/presigned-upload`）**
   - 由後端檢核租戶、目標 Bucket 存在性，並透過 `ObjectKeyHelper` 消毒檔名（防範 `../` 路徑穿越）與依 `createdAt` 產生結構化路徑（防跨日 Date Drift）。
   - 使用保密於後端的 `SecretKey`，為「**單一 Bucket + 單一 Object Key + 單一 HTTP Method（`PUT`）+ 指定時效（1~1440 分鐘）**」簽發最小權限 URL，前端無法越權讀取、列出或刪除其他物件。
2. **中繼資料記帳與實體位置解耦**
   - 核發 URL 時即於 `s3_object_metadata` 建立 `PENDING_UPLOAD` 紀錄並回傳 UUID `fileId`。
   - 所有下游業務系統只需保存 `fileId`，完全不需耦合底層 Bucket 名稱或 S3 廠商細節。
3. **不輕信前端的伺服器端驗收（`POST /api/v1/files/{fileId}/confirm`）**
   - 前端回報上傳完成後，後端會主動對 S3 發起輕量 `HeadObject`（`doesObjectExist`）確認實體物件確實存在，才將狀態從 `PENDING_UPLOAD` 推進為 `ACTIVE`；若尚未上傳則明確回傳 `502 STORAGE_ERROR`，徹底杜絕幽靈紀錄。

---

## 4. 預簽名上傳與預覽／下載完整時序圖

```mermaid
sequenceDiagram
    autonumber
    actor Client as 前端 / 呼叫端
    participant API as s3-module (:8080)
    participant DB as RDBMS (s3_object_metadata)
    participant S3 as MinIO / RustFS / AWS S3 (:9000)

    Note over Client, S3: 階段一：預簽名直傳上傳 (Upload)
    Client->>API: POST /api/v1/files/presigned-upload (檔名, 租戶, 時效)
    API->>S3: HeadBucket 檢查目標 Bucket 是否已建立
    API->>API: 產生 fileId 與安全 objectKey，離線計算 SigV4 PUT URL
    API->>DB: INSERT (fileId, bucket, objectKey, status = PENDING_UPLOAD)
    API-->>Client: 201 Created (fileId, url)

    Client->>S3: HTTP PUT {url} (Body 為純二進位檔案本體，不經過後端)
    S3->>S3: 驗證 X-Amz-Signature 與時效，寫入物件
    S3-->>Client: 200 OK (含 ETag)

    Client->>API: POST /api/v1/files/{fileId}/confirm (contentLength)
    API->>S3: HeadObject 確認實體物件已存在
    API->>DB: UPDATE status = ACTIVE, content_length
    API-->>Client: 200 OK (FileRetrievedResource)

    Note over Client, S3: 階段二：預簽名預覽 / 下載 (Download & Preview)
    Client->>API: GET /api/v1/files/{fileId}/presigned-url?download=false
    API->>DB: SELECT metadata by fileId
    API->>API: 離線計算 SigV4 GET URL (附 inline/attachment 與 UTF-8 Content-Type)
    API-->>Client: 200 OK (url)

    Client->>S3: 瀏覽器直開 HTTP GET {url} (不經過後端)
    S3-->>Client: 200 OK (附 Content-Disposition 與 Content-Type 串流)
```

---

## 5. AWS SigV4 離線簽章原理與實務注意事項

### 5.1 為什麼簽發預簽名網址幾乎是「零延遲」？
AWS SDK v2 的 `S3Presigner`（封裝於 `S3BlobStorageManagerAdapter`）在產生預簽名 URL 時**不會發起任何網路連線給 S3 簽名**，而是直接在本機使用 `SecretKey` 對請求要素計算 HMAC-SHA256 雜湊，並將結果編碼為 Query String：

| Query 參數 | 意義與防篡改作用 |
| :--- | :--- |
| `X-Amz-Algorithm` | 簽章演算法（固定為 `AWS4-HMAC-SHA256`） |
| `X-Amz-Credential` | 簽發者 Access Key、日期、Region 與服務名稱（不含 Secret Key） |
| `X-Amz-Date` | 簽章產生的 UTC 時間戳記（如 `20261225T080000Z`） |
| `X-Amz-Expires` | 有效秒數（由 `expiryMinutes * 60` 換算，上限依 S3 協議最長 7 天） |
| `X-Amz-SignedHeaders` | 納入簽章校驗的 HTTP Header（預設為 `host`） |
| `X-Amz-Signature` | 64 位元十六進位 HMAC-SHA256 數位簽章 |

### 5.2 常見踩坑與安全邊界
1. **不可更動 URL 任何字元或混用 Method**：簽章已綁定 `PUT`/`GET` 方法、路徑與所有 Query 參數；改動任一字元、用 `POST` 送出或手動附帶額外 `Authorization` Header，S3 都會直接回 `403 SignatureDoesNotMatch`。
2. **純二進位上傳（不可使用 `multipart/form-data`）**：S3 `PUT` 會將整個 HTTP Body 視為檔案本體直接落盤；若在 Postman 或前端誤用 `form-data`，檔案頭尾會被寫入 `----Boundary` 表單字串導致 PDF／圖片損毀。
3. **時效過期與時鐘偏移（Clock Skew）**：超過 `X-Amz-Expires` 或應用程式主機與 S3 容器系統時間落差過大時，S3 會回 `403 AccessDenied: Request has expired`。
4. **Docker / Kubernetes 內外網端點分離（`s3.public-endpoint`）**：
   - 若後端以內網位址（如 `http://rustfs:9000`）連線 S3，但瀏覽器需由外部網域（如 `https://s3.example.com`）直傳，因為 `host` 納入 SigV4 簽章，直接替換字串會驗簽失敗。
   - 本專案於 `S3Properties` 提供 `s3.public-endpoint`：讓 `S3Client` 走內網 `endpoint`，同時讓 `S3Presigner` 以公開 `public-endpoint` 進行簽章。
5. **跨廠商 Checksum 相容（`s3.checksum-when-required=true`）**：
   - AWS SDK v2.30+ 預設啟用 Flexible Checksum 標頭，部分第三方 S3 實作（RustFS、舊版 MinIO、Cloudflare R2）於預簽名 PUT 時可能回 `400 Bad Request`；本專案預設設定為 `WHEN_REQUIRED` 確保跨廠商相容。
6. **瀏覽器預覽防亂碼與中文檔名**：
   - `download=false`（預覽）會於簽章參數附加 `response-content-disposition=inline; filename*=UTF-8''...` 與 `response-content-type`（針對 `.md`、`.txt`、`.json`、`.csv`、`.html`、`.xml`、`.svg` 自動補上 `charset=utf-8`），避免 Windows 繁中瀏覽器退回 MS950 導致亂碼。
   - `download=true`（強制下載）則設定 `attachment`，不強制覆寫 `Content-Type`。

---

## 6. 本專案四大上傳模式選型決策指南

`s3-module` 同時內建四種上傳能力，導入的業務微服務可依**檔案大小、併發規模與正式區隔離要求**直接選型：

```mermaid
flowchart TD
    Start["微服務需要實作檔案上傳"] --> Q1{"單檔大小是否常超過 100 MB (或需斷點續傳)?"}
    Q1 -->|"是"| M4["模式四：大檔案分段上傳 (/api/v1/multipart-uploads)"]
    Q1 -->|"否"| Q2{"是否為前端瀏覽器直傳或中高併發場景?"}
    Q2 -->|"否 (純後端小檔/微服務內傳)"| M1["模式一：後端單檔代傳 (/api/v1/files 或 /api/v1/files/default)"]
    Q2 -->|"是 (需保護後端頻寬)"| Q3{"是否要求正式區零孤兒污染或需防毒隔離檢核?"}
    Q3 -->|"是 (對外公開/合規表單)"| M3["模式三：兩段式雙桶暫存搬遷 (/staging/presigned-upload + /bind)"]
    Q3 -->|"否 (內部信任系統/追求零拷貝低延遲)"| M2["模式二：單桶預簽名直傳 (/presigned-upload + /confirm)"]
```

| 模式 | 對應 API | 經過後端流量 | 實體隔離程度 | 適用場景 |
| :--- | :--- | :---: | :--- | :--- |
| **模式一：後端單檔代傳** | `POST /api/v1/files`<br>`POST /api/v1/files/default` | 是 | 單桶直接入正式區 | 小檔案（< 10 MB）、背景排程報表匯出、內部服務間直接傳檔 |
| **模式二：單桶預簽名直傳** | `POST /api/v1/files/presigned-upload`<br>`POST /api/v1/files/{fileId}/confirm` | **否（直連 S3）** | 單桶（靠 DB `status` 區分） | 內部系統前端直傳、重視零拷貝低延遲且信任度高之場景 |
| **模式三：兩段式雙桶搬遷** | `POST /api/v1/files/staging/presigned-upload`<br>`POST /api/v1/files/{fileId}/bind` | **否（直連 S3）** | **雙桶實體隔離（Temp → Formal）** | 對外公開業務表單（防棄單污染正式桶）、需插拔防毒與合規檢核 |
| **模式四：大檔案分段上傳** | `POST /api/v1/multipart-uploads` 全套端點 | **否（分片直連 S3）** | 支援並行分片與中止清理 | > 100 MB 至 5 TB 影音、備份封存檔，支援多片並行與失敗單片重傳 |

---

## 7. 相關文件索引

- [預簽名直傳測試情境（分冊二）](../testing/02-presigned-url-scenarios.md)
- [Port 與 Adapter 架構設計](port-adapter-design.md)
- [兩段式檔案上傳模式架構分析](two-phase-file-upload-analysis.md)
- [大檔案分段上傳機制與流程設計](multipart-upload-design.md)
- [S3 協議基礎說明](../s3-protocol.md)
- [手動建立 Bucket 與 CORS / Lifecycle 設定指南](../guide/bucket-setup-guide.md)
