package com.example.module.infrastructure.adapter.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileMigrationGottenResult;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.port.out.MultipartUploadSessionRepositoryPort;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * H2 持久化儲存庫適配器整合測試。
 * <p>
 * 驗證 {@link FileMetadataRepositoryPort} 與 {@link MultipartUploadSessionRepositoryPort}
 * 在真實 H2 資料庫與 JPA 實體對映下的讀寫與刪除行為。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PersistenceRepositoryAdapterIntegrationTest {

    @Autowired
    private FileMetadataRepositoryPort fileMetadataRepositoryPort;

    @Autowired
    private MultipartUploadSessionRepositoryPort multipartSessionRepositoryPort;

    /**
     * Feature: H2 檔案中繼資料儲存庫持久化
     * Scenario: 新增、查詢、更新並刪除檔案中繼資料紀錄
     *   Given 一筆有效 FileGottenResult 檔案中繼資料
     *   When 透過 FileMetadataRepositoryPort 依序執行 save、findByFileId 與 deleteByFileId
     *   Then H2 資料表應正確儲存、讀回並刪除該筆紀錄
     */
    @Test
    void fileMetadataRepositoryPersistsAndDeletesInH2() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 21, 0);
        FileGottenResult metadata = new FileGottenResult(
                "h2-file-1", "tenant-1", "test-bucket", "tenant-1/2026/12/25/h2-file-1_doc.pdf",
                "doc.pdf", "application/pdf", 4096L, "ACTIVE", now, now);

        fileMetadataRepositoryPort.save(metadata);

        assertThat(fileMetadataRepositoryPort.findByFileId("h2-file-1"))
                .isPresent()
                .get()
                .extracting(FileGottenResult::objectKey, FileGottenResult::contentLength)
                .containsExactly("tenant-1/2026/12/25/h2-file-1_doc.pdf", 4096L);

        fileMetadataRepositoryPort.deleteByFileId("h2-file-1");
        assertThat(fileMetadataRepositoryPort.findByFileId("h2-file-1")).isEmpty();
    }

    /**
     * Feature: H2 分段上傳工作階段儲存庫持久化
     * Scenario: 新增分段上傳工作階段並更新狀態為 COMPLETED
     *   Given 一筆狀態為 INITIATED 的分段上傳工作階段紀錄
     *   When 透過 MultipartUploadSessionRepositoryPort 儲存並以相同 uploadId 更新為 COMPLETED
     *   Then H2 資料表應正確反映更新後的 COMPLETED 狀態
     */
    @Test
    void multipartUploadSessionRepositoryPersistsAndUpdatesInH2() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 21, 5);
        MultipartUploadGottenResult initiated = new MultipartUploadGottenResult(
                "h2-upload-1", "h2-file-2", "tenant-1", "test-bucket",
                "tenant-1/2026/12/25/h2-file-2_video.mp4", "video.mp4", "video/mp4",
                "INITIATED", now, now);
        multipartSessionRepositoryPort.save(initiated);

        MultipartUploadGottenResult completed = new MultipartUploadGottenResult(
                "h2-upload-1", "h2-file-2", "tenant-1", "test-bucket",
                "tenant-1/2026/12/25/h2-file-2_video.mp4", "video.mp4", "video/mp4",
                "COMPLETED", now, now.plusMinutes(2));
        multipartSessionRepositoryPort.save(completed);

        assertThat(multipartSessionRepositoryPort.findByUploadId("h2-upload-1"))
                .isPresent()
                .get()
                .extracting(MultipartUploadGottenResult::status, MultipartUploadGottenResult::fileId)
                .containsExactly("COMPLETED", "h2-file-2");
    }

    /**
     * Feature: H2 兩段式上傳 CAS 狀態轉換與逾時搬遷查詢
     * Scenario: 驗證 PENDING_UPLOAD -> INITIALIZED -> ACTIVE 原子條件更新與逾時紀錄掃描
     *   Given 一筆儲存於 s3-temp-bucket 且狀態為 PENDING_UPLOAD 的檔案中繼資料
     *   When 依序執行 tryTransitionStatus(INITIALIZED)、findStaleByStatus 與 tryCompleteBinding(ACTIVE)
     *   Then 合法狀態轉換應回傳 true、重複 CAS 搶鎖應回傳 false、逾時查詢應帶出目標正式桶且完成後 bucket 應切換為 s3-test-bucket
     */
    @Test
    void twoPhaseCasTransitionsAndStaleQueryWorkInH2() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 25, 10, 0);
        FileGottenResult staging = new FileGottenResult(
                "h2-2p-1", "tenant-1", "s3-temp-bucket", "tenant-1/2026/12/25/h2-2p-1_contract.pdf",
                "contract.pdf", "application/pdf", null, "PENDING_UPLOAD", createdAt, createdAt);
        fileMetadataRepositoryPort.save(staging);

        boolean movedToInit = fileMetadataRepositoryPort.tryTransitionStatus(
                "h2-2p-1", List.of("PENDING_UPLOAD", "FAILED"), "INITIALIZED",
                "s3-test-bucket", 4096L, createdAt.plusSeconds(10));
        assertThat(movedToInit).isTrue();

        // 重複嘗試由 PENDING_UPLOAD 搶鎖應失敗
        boolean duplicateInit = fileMetadataRepositoryPort.tryTransitionStatus(
                "h2-2p-1", List.of("PENDING_UPLOAD", "FAILED"), "INITIALIZED",
                "s3-test-bucket", 4096L, createdAt.plusSeconds(11));
        assertThat(duplicateInit).isFalse();

        List<FileMigrationGottenResult> stale = fileMetadataRepositoryPort.findStaleByStatus(
                "INITIALIZED", createdAt.plusMinutes(5));
        assertThat(stale).hasSize(1);
        assertThat(stale.getFirst().sourceBucket()).isEqualTo("s3-temp-bucket");
        assertThat(stale.getFirst().targetBucket()).isEqualTo("s3-test-bucket");

        boolean completed = fileMetadataRepositoryPort.tryCompleteBinding(
                "h2-2p-1", "INITIALIZED", "s3-test-bucket",
                staging.objectKey(), "ACTIVE", 4096L, createdAt.plusSeconds(20));
        assertThat(completed).isTrue();

        assertThat(fileMetadataRepositoryPort.findByFileId("h2-2p-1"))
                .isPresent()
                .get()
                .extracting(FileGottenResult::bucket, FileGottenResult::status, FileGottenResult::contentLength)
                .containsExactly("s3-test-bucket", "ACTIVE", 4096L);
    }
}
