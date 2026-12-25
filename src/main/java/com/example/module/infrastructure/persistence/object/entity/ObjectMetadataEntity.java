package com.example.module.infrastructure.persistence.object.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 物件中繼資料持久化實體 (Infrastructure Layer - Persistence Entity)。
 * <p>
 * 對應資料表 {@code s3_object_metadata}，作為系統內所有上傳檔案（單檔直傳、預簽名直傳與大檔案分段上傳）
 * 的統一主索引紀錄。
 * <p>
 * <b>核心用途：</b>
 * <ul>
 *   <li>以 UUID {@code file_id} 解耦對外識別碼與底層 S3 實體位置（{@code bucket}、{@code object_key}）。</li>
 *   <li>固化建立當下推導之 {@code object_key}，防止跨日 Date Drift 導致 404。</li>
 *   <li>保留未消毒前之 {@code original_file_name} 與 {@code content_type}，供下載與預覽還原正確檔名與編碼。</li>
 *   <li>追蹤檔案生命週期狀態（{@code PENDING_UPLOAD} → {@code INITIALIZED} → {@code ACTIVE} / {@code FAILED} / {@code ABORTED}）並提供多租戶與對帳索引基礎。</li>
 *   <li>透過 {@code @Version} 樂觀鎖與 {@code target_bucket} 欄位防範兩段式搬遷併發覆寫並支援逾時對帳補償。</li>
 * </ul>
 * <p>
 * 本實體嚴格隔離於基礎設施層，對外由 {@code ObjectMetadataRepositoryAdapter}
 * 轉換為純資料載體 {@code FileGottenResult} 與 {@code FileMigrationGottenResult}。
 */
@Entity
@Table(name = "s3_object_metadata", indexes = {
        @Index(name = "idx_s3_object_bucket_key", columnList = "bucket, object_key"),
        @Index(name = "idx_s3_object_tenant", columnList = "tenant_id"),
        @Index(name = "idx_s3_object_status_updated", columnList = "status, updated_at")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ObjectMetadataEntity {

    /**
     * 檔案唯一識別碼（主鍵，UUID 字串）。
     * <p>
     * 對外 API 均透過此識別碼操作檔案，隱藏底層 S3 Bucket 與實體路徑細節。
     */
    @Id
    @Column(name = "file_id", length = 64, nullable = false)
    private String fileId;

    /**
     * 所屬租戶識別碼（未指定時由應用層寫入 {@code default}，支援多租戶隔離與容量統計）。
     */
    @Column(name = "tenant_id", length = 128, nullable = false)
    private String tenantId;

    /**
     * 物件所屬之 S3 Bucket 名稱（由呼叫端明確指定且須已於儲存服務手動建立）。
     */
    @Column(name = "bucket", length = 128, nullable = false)
    private String bucket;

    /**
     * S3 完整物件鍵值（單一 Key 上限遵循 S3 協議 1024 bytes）。
     * <p>
     * 由 {@code ObjectKeyHelper} 於建立時依 {@code createdAt} 產生並持久化，確保後續存取路徑一致。
     */
    @Column(name = "object_key", length = 1024, nullable = false)
    private String objectKey;

    /**
     * 原始檔案名稱（保留未消毒前的中文與空白字元，供下載／預覽產出 RFC 5987 UTF-8 檔名標頭）。
     */
    @Column(name = "original_file_name", length = 512, nullable = false)
    private String originalFileName;

    /**
     * 檔案 MIME 類型（可為 null，例如 {@code application/pdf}、{@code text/markdown}）。
     */
    @Column(name = "content_type", length = 256)
    private String contentType;

    /**
     * 檔案位元組長度（可為 null）。
     * <p>
     * 單檔直接上傳時立即寫入；預簽名直傳與分段上傳於 {@code PENDING_UPLOAD} 階段為 null，
     * 待確認或合併完成後補寫實際大小。
     */
    @Column(name = "content_length")
    private Long contentLength;

    /**
     * 兩段式搬遷期間記錄之目標正式 Bucket 名稱（可為 null）。
     * <p>
     * 當狀態進入 {@code INITIALIZED} 時寫入欲晉升之正式區 Bucket，供逾時對帳補償任務在 Pod 崩潰或
     * 資料庫更新失敗後仍能準確核對正式區物件存在性；綁定完成轉為 {@code ACTIVE} 時清空。
     */
    @Column(name = "target_bucket", length = 128)
    private String targetBucket;

    /**
     * 檔案生命週期狀態。
     * <ul>
     *   <li>{@code PENDING_UPLOAD}：已分配 {@code fileId} 與 {@code objectKey}，等待客戶端直傳至 S3 或暫存區。</li>
     *   <li>{@code INITIALIZED}：兩段式綁定搬遷中（TCC Try 階段），正由暫存區複製至正式區。</li>
     *   <li>{@code ACTIVE}：實體物件已確認存在於正式區，可供查詢、下載與複製。</li>
     *   <li>{@code FAILED}：兩段式搬遷失敗，保留暫存檔於 Temp Bucket 供排查或重試。</li>
     *   <li>{@code ABORTED}：對應分段上傳已中止，S3 端無有效實體物件。</li>
     * </ul>
     */
    @Column(name = "status", length = 32, nullable = false)
    private String status;

    /**
     * JPA 樂觀鎖版本號。
     * <p>
     * 防止使用者重試綁定與背景補償排程同時更新同一筆中繼資料導致狀態互相覆寫。
     */
    @Version
    @Column(name = "version")
    private Long version;

    /**
     * 中繼資料建立時間（亦作為 {@code object_key} 內嵌日期分層之基準時間）。
     */
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /**
     * 中繼資料最後更新時間（狀態轉換或補寫檔案大小時更新）。
     */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
