package com.example.module.infrastructure.persistence.object.repository;

import com.example.module.infrastructure.persistence.object.entity.ObjectMetadataEntity;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 物件中繼資料 Spring Data JPA Repository (Infrastructure Layer)。
 * <p>
 * 除標準 CRUD 外，提供資料庫層級原子性條件更新（Compare-And-Swap, CAS）與逾時搬遷紀錄查詢，
 * 支援兩段式檔案上傳模式防範併發覆寫與卡死狀態補償對帳。
 */
public interface ObjectMetadataJpaRepository extends JpaRepository<ObjectMetadataEntity, String> {

    /**
     * 以條件式原子更新（CAS）轉換檔案狀態並記錄目標正式 Bucket。
     *
     * @param fileId           檔案唯一識別碼
     * @param expectedStatuses 允許執行轉換的預期目前狀態集合
     * @param targetStatus     目標狀態
     * @param targetBucket     目標正式 Bucket（搬遷初始化時寫入，可為 null）
     * @param contentLength    選填檔案大小（為 null 時保留原值）
     * @param updatedAt        更新時間
     * @return 受影響的資料列數（{@code 1} 表示轉換成功，{@code 0} 表示紀錄不存在或狀態已被併發異動）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ObjectMetadataEntity e
            SET e.status = :targetStatus,
                e.targetBucket = :targetBucket,
                e.contentLength = COALESCE(:contentLength, e.contentLength),
                e.updatedAt = :updatedAt,
                e.version = COALESCE(e.version, 0L) + 1L
            WHERE e.fileId = :fileId
              AND e.status IN :expectedStatuses
            """)
    int tryTransitionStatus(
            @Param("fileId") String fileId,
            @Param("expectedStatuses") Collection<String> expectedStatuses,
            @Param("targetStatus") String targetStatus,
            @Param("targetBucket") String targetBucket,
            @Param("contentLength") Long contentLength,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 以條件式原子更新（CAS）完成兩段式檔案綁定，將所屬 Bucket 切換為正式區並清除暫存目標欄位。
     *
     * @param fileId          檔案唯一識別碼
     * @param expectedStatus  預期目前狀態（通常為 {@code INITIALIZED}）
     * @param formalBucket    正式區 Bucket 名稱
     * @param formalObjectKey 正式區完整物件鍵值
     * @param activeStatus    完成狀態（通常為 {@code ACTIVE}）
     * @param contentLength   選填檔案大小（為 null 時保留原值）
     * @param updatedAt       更新時間
     * @return 受影響的資料列數（{@code 1} 表示完成更新，{@code 0} 表示狀態已非預期值）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ObjectMetadataEntity e
            SET e.bucket = :formalBucket,
                e.objectKey = :formalObjectKey,
                e.targetBucket = null,
                e.status = :activeStatus,
                e.contentLength = COALESCE(:contentLength, e.contentLength),
                e.updatedAt = :updatedAt,
                e.version = COALESCE(e.version, 0L) + 1L
            WHERE e.fileId = :fileId
              AND e.status = :expectedStatus
            """)
    int tryCompleteBinding(
            @Param("fileId") String fileId,
            @Param("expectedStatus") String expectedStatus,
            @Param("formalBucket") String formalBucket,
            @Param("formalObjectKey") String formalObjectKey,
            @Param("activeStatus") String activeStatus,
            @Param("contentLength") Long contentLength,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 查詢處於指定狀態且最後更新時間早於門檻值之過期紀錄（供逾時搬遷補償排程對帳使用）。
     *
     * @param status        欲掃描的狀態（通常為 {@code INITIALIZED}）
     * @param updatedBefore 逾時時間門檻
     * @return 符合條件的持久化實體清單
     */
    List<ObjectMetadataEntity> findByStatusAndUpdatedAtBefore(String status, LocalDateTime updatedBefore);
}
