package com.example.module.infrastructure.persistence.multipart.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 分段上傳工作階段持久化實體 (Infrastructure Layer - Persistence Entity)。
 * <p>
 * 對應資料表 {@code s3_multipart_upload_session}，專門用於追蹤大檔案 S3 Multipart Upload
 * 多步驟交易的生命週期，並與檔案主表 {@code s3_object_metadata} 以 {@code file_id} 進行邏輯關聯。
 * <p>
 * <b>核心用途：</b>
 * <ul>
 *   <li>追蹤 S3 {@code uploadId} 工作階段演進（{@code INITIATED} → {@code COMPLETED} / {@code ABORTED}）。</li>
 *   <li>冗餘保存 {@code bucket} 與 {@code objectKey}，讓高頻分片預簽名簽發可單表以主鍵 O(1) 查詢、無須 JOIN。</li>
 *   <li>作為狀態機防呆護欄，阻擋對已結束（{@code COMPLETED} / {@code ABORTED}）工作階段的重複請求。</li>
 *   <li>搭配索引 {@code idx_s3_multipart_status} 與 {@code created_at}，供日後定期掃描清理逾時孤兒分片。</li>
 * </ul>
 * <p>
 * 本實體嚴格隔離於基礎設施層，對外由 {@code MultipartUploadSessionRepositoryAdapter}
 * 轉換為純資料載體 {@code MultipartUploadGottenResult}。
 */
@Entity
@Table(name = "s3_multipart_upload_session", indexes = {
        @Index(name = "idx_s3_multipart_file_id", columnList = "file_id"),
        @Index(name = "idx_s3_multipart_status", columnList = "status")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MultipartUploadSessionEntity {

    /**
     * S3 分段上傳唯一識別碼（主鍵）。
     * <p>
     * 由底層物件儲存服務（AWS S3 / RustFS / MinIO）於初始化時產生，
     * 考量部分實作回傳較長的 Base64 字串，欄位長度預留至 256 字元。
     */
    @Id
    @Column(name = "upload_id", length = 256, nullable = false)
    private String uploadId;

    /**
     * 關聯檔案唯一識別碼（邏輯關聯至 {@code s3_object_metadata.file_id}）。
     * <p>
     * 不建立資料庫實體外鍵約束，供分段合併完成或中止時同步更新檔案主表狀態。
     */
    @Column(name = "file_id", length = 64, nullable = false)
    private String fileId;

    /**
     * 所屬租戶識別碼（冗餘欄位，便於工作階段稽核與多租戶統計）。
     */
    @Column(name = "tenant_id", length = 128, nullable = false)
    private String tenantId;

    /**
     * 目標 S3 Bucket 名稱（冗餘欄位，使簽發分片預簽名 URL 時無須 JOIN 檔案主表）。
     */
    @Column(name = "bucket", length = 128, nullable = false)
    private String bucket;

    /**
     * S3 完整物件鍵值（冗餘欄位，初始化時依 {@code createdAt} 固化以防止跨日 Date Drift）。
     */
    @Column(name = "object_key", length = 1024, nullable = false)
    private String objectKey;

    /**
     * 原始檔案名稱（未消毒前之完整檔名，供回應展示與問題排查）。
     */
    @Column(name = "original_file_name", length = 512, nullable = false)
    private String originalFileName;

    /**
     * 檔案 MIME 類型（可為 null，例如 {@code application/gzip}、{@code video/mp4}）。
     */
    @Column(name = "content_type", length = 256)
    private String contentType;

    /**
     * 分段上傳工作階段狀態。
     * <ul>
     *   <li>{@code INITIATED}：進行中，允許簽發分片 URL、合併完成或中止。</li>
     *   <li>{@code COMPLETED}：已完成合併，物件正式生效，不可再操作。</li>
     *   <li>{@code ABORTED}：已中止並通知 S3 釋放暫存分片，不可再操作。</li>
     * </ul>
     */
    @Column(name = "status", length = 32, nullable = false)
    private String status;

    /**
     * 工作階段初始化建立時間（可供逾時孤兒分片掃描排程作為判定基準）。
     */
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /**
     * 工作階段最後狀態更新時間（完成合併或中止時更新）。
     */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
