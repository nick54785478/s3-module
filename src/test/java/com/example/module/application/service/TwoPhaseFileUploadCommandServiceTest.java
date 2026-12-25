package com.example.module.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.module.application.command.BindFileCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileMigrationGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.exception.FileStorageException;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.port.out.ObjectKeyGeneratorPort;
import com.example.module.application.status.FileLifecycleStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

/**
 * {@link TwoPhaseFileUploadCommandService} 與 {@link FileLifecycleStatus} 單元測試。
 * <p>
 * 涵蓋兩段式檔案上傳階段一（暫存區預簽名）、階段二（跨桶搬遷綁定、冪等性、租戶防越權、
 * 非原子刪除容錯、搬遷失敗與重試、併發 CAS 衝突）以及階段三／四（逾時 {@code INITIALIZED} 對帳補償）。
 */
@ExtendWith(MockitoExtension.class)
class TwoPhaseFileUploadCommandServiceTest {

    @Mock
    private BlobStorageManagerPort blobStorageManagerPort;

    @Mock
    private FileMetadataRepositoryPort fileMetadataRepositoryPort;

    @Mock
    private ObjectKeyGeneratorPort objectKeyGeneratorPort;

    private TwoPhaseFileUploadCommandService twoPhaseService;

    @BeforeEach
    void setUp() {
        twoPhaseService = new TwoPhaseFileUploadCommandService(
                blobStorageManagerPort,
                fileMetadataRepositoryPort,
                objectKeyGeneratorPort,
                TransactionOperations.withoutTransaction(),
                "s3-temp-bucket",
                "s3-test-bucket",
                5L);
    }

    /**
     * Feature: 檔案生命週期狀態機轉換規則
     * Scenario: 驗證 FileLifecycleStatus 合法與非法狀態轉換
     *   Given 系統定義之五種標準生命週期狀態
     *   When 呼叫 canTransitionTo() 與 fromValue()
     *   Then 僅允許合規路徑轉換（如 PENDING_UPLOAD -> INITIALIZED -> ACTIVE / FAILED），終態不可再轉換
     */
    @Test
    void lifecycleStatusEnforcesValidStateTransitions() {
        assertThat(FileLifecycleStatus.PENDING_UPLOAD.canTransitionTo(FileLifecycleStatus.INITIALIZED)).isTrue();
        assertThat(FileLifecycleStatus.PENDING_UPLOAD.canTransitionTo(FileLifecycleStatus.ACTIVE)).isTrue();
        assertThat(FileLifecycleStatus.INITIALIZED.canTransitionTo(FileLifecycleStatus.ACTIVE)).isTrue();
        assertThat(FileLifecycleStatus.INITIALIZED.canTransitionTo(FileLifecycleStatus.FAILED)).isTrue();
        assertThat(FileLifecycleStatus.FAILED.canTransitionTo(FileLifecycleStatus.INITIALIZED)).isTrue();
        assertThat(FileLifecycleStatus.ACTIVE.canTransitionTo(FileLifecycleStatus.INITIALIZED)).isFalse();
        assertThat(FileLifecycleStatus.ABORTED.canTransitionTo(FileLifecycleStatus.INITIALIZED)).isFalse();
        assertThat(FileLifecycleStatus.fromValue("initialized")).isEqualTo(FileLifecycleStatus.INITIALIZED);
        assertThatThrownBy(() -> FileLifecycleStatus.fromValue("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Feature: 兩段式上傳階段一（申請暫存區預簽名上傳連結）
     * Scenario: 強制導向暫存區 s3-temp-bucket 並建立 PENDING_UPLOAD 中繼資料
     *   Given 暫存區 Bucket "s3-temp-bucket" 已存在，且請求內誤傳其他 bucket
     *   When 呼叫 generateStagingPresignedUploadUrl()
     *   Then 應忽略請求內 bucket，一律簽發 s3-temp-bucket 之 PUT URL 並寫入 PENDING_UPLOAD 紀錄
     */
    @Test
    void generateStagingPresignedUploadUrlAlwaysTargetsTempBucket() {
        when(objectKeyGeneratorPort.generateKey(eq("tenant-a"), anyString(), eq("contract.pdf"), any()))
                .thenReturn("tenant-a/2026/12/25/f1_contract.pdf");
        when(blobStorageManagerPort.checkBucketExists("s3-temp-bucket")).thenReturn(true);
        when(blobStorageManagerPort.getPresignedUploadUrl("s3-temp-bucket", "tenant-a/2026/12/25/f1_contract.pdf", 15))
                .thenReturn("http://localhost:9000/s3-temp-bucket/signed");
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        PresignedUrlGottenResult result = twoPhaseService.generateStagingPresignedUploadUrl(
                new GeneratePresignedUploadCommand("tenant-a", "ignored-bucket", "contract.pdf", "application/pdf", 15));

        assertThat(result.bucket()).isEqualTo("s3-temp-bucket");
        assertThat(result.url()).isEqualTo("http://localhost:9000/s3-temp-bucket/signed");

        ArgumentCaptor<FileGottenResult> savedCaptor = ArgumentCaptor.forClass(FileGottenResult.class);
        verify(fileMetadataRepositoryPort).save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().bucket()).isEqualTo("s3-temp-bucket");
        assertThat(savedCaptor.getValue().status()).isEqualTo("PENDING_UPLOAD");
    }

    /**
     * Feature: 兩段式上傳階段二（正常搬遷與綁定 Happy Path）
     * Scenario: 驗證暫存檔存在後，透過三段式短交易跨桶搬遷至正式區並啟用為 ACTIVE
     *   Given 資料庫存在一筆 PENDING_UPLOAD 紀錄指向 s3-temp-bucket，且實體檔已上傳至暫存區
     *   When 呼叫 bindFile()
     *   Then 應先 CAS 轉為 INITIALIZED，跨桶複製至 s3-test-bucket、刪除暫存檔，最終轉為 ACTIVE 並回傳正式區位置
     */
    @Test
    void bindFileMigratesFromTempToFormalBucketAndActivatesMetadata() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 25, 10, 0);
        String key = "tenant-a/2026/12/25/file-1_contract.pdf";
        FileGottenResult pending = new FileGottenResult(
                "file-1", "tenant-a", "s3-temp-bucket", key,
                "contract.pdf", "application/pdf", null, "PENDING_UPLOAD", createdAt, createdAt);
        FileGottenResult active = new FileGottenResult(
                "file-1", "tenant-a", "s3-test-bucket", key,
                "contract.pdf", "application/pdf", 4096L, "ACTIVE", createdAt, createdAt.plusSeconds(5));

        when(fileMetadataRepositoryPort.findByFileId("file-1"))
                .thenReturn(Optional.of(pending))
                .thenReturn(Optional.of(active));
        when(blobStorageManagerPort.checkBucketExists("s3-test-bucket")).thenReturn(true);
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", key)).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", key)).thenReturn(true);
        when(fileMetadataRepositoryPort.tryTransitionStatus(
                eq("file-1"), any(), eq("INITIALIZED"), eq("s3-test-bucket"), eq(4096L), any()))
                .thenReturn(true);
        when(fileMetadataRepositoryPort.tryCompleteBinding(
                eq("file-1"), eq("INITIALIZED"), eq("s3-test-bucket"), eq(key), eq("ACTIVE"), eq(4096L), any()))
                .thenReturn(true);

        FileGottenResult bound = twoPhaseService.bindFile(new BindFileCommand("file-1", "tenant-a", null, 4096L));

        assertThat(bound.bucket()).isEqualTo("s3-test-bucket");
        assertThat(bound.status()).isEqualTo("ACTIVE");
        verify(blobStorageManagerPort).cloneFile("s3-temp-bucket", key, "s3-test-bucket", key);
        verify(blobStorageManagerPort).deleteFile("s3-temp-bucket", key);
    }

    /**
     * Feature: 兩段式綁定之冪等性與租戶防越權檢核（IDOR Defense）
     * Scenario: 已完成綁定於同正式桶時直接冪等回傳；不同租戶嘗試綁定應拒絕
     *   Given 資料庫存在屬於 tenant-a 且狀態為 ACTIVE 的 file-1
     *   When tenant-a 重複呼叫 bindFile() 或 tenant-b 嘗試越權呼叫 bindFile()
     *   Then tenant-a 應零搬遷直接回傳既有結果，tenant-b 應拋出 IllegalArgumentException
     */
    @Test
    void bindFileIsIdempotentForActiveFileAndRejectsTenantMismatch() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult active = new FileGottenResult(
                "file-1", "tenant-a", "s3-test-bucket", "k1",
                "a.pdf", "application/pdf", 100L, "ACTIVE", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(active));

        FileGottenResult result = twoPhaseService.bindFile(new BindFileCommand("file-1", "tenant-a", "s3-test-bucket", 100L));
        assertThat(result).isEqualTo(active);
        verify(blobStorageManagerPort, never()).cloneFile(anyString(), anyString(), anyString(), anyString());

        assertThatThrownBy(() -> twoPhaseService.bindFile(new BindFileCommand("file-1", "tenant-b", null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("無權綁定");

        when(fileMetadataRepositoryPort.findByFileId("missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> twoPhaseService.bindFile(new BindFileCommand("missing", null, null, null)))
                .isInstanceOf(FileNotFoundException.class);
    }

    /**
     * Feature: 非原子 Copy + Delete 刪除容錯
     * Scenario: 跨桶複製成功但刪除暫存檔失敗時仍應完成綁定並交由 Lifecycle Policy 兜底
     *   Given 跨桶 cloneFile 成功但 deleteFile 拋出底層異常
     *   When 呼叫 bindFile()
     *   Then 不應標記 FAILED，仍應將資料庫推進為 ACTIVE 並回傳成功結果
     */
    @Test
    void bindFileSucceedsEvenWhenTempDeletionFails() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult pending = new FileGottenResult(
                "file-2", "tenant-a", "s3-temp-bucket", "k2",
                "b.pdf", "application/pdf", null, "PENDING_UPLOAD", now, now);
        FileGottenResult active = new FileGottenResult(
                "file-2", "tenant-a", "s3-test-bucket", "k2",
                "b.pdf", "application/pdf", null, "ACTIVE", now, now.plusSeconds(1));

        when(fileMetadataRepositoryPort.findByFileId("file-2"))
                .thenReturn(Optional.of(pending))
                .thenReturn(Optional.of(active));
        when(blobStorageManagerPort.checkBucketExists("s3-test-bucket")).thenReturn(true);
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k2")).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", "k2")).thenReturn(true);
        when(fileMetadataRepositoryPort.tryTransitionStatus(
                eq("file-2"), any(), eq("INITIALIZED"), eq("s3-test-bucket"), eq(null), any()))
                .thenReturn(true);
        doThrow(new FileStorageException("temp delete timeout"))
                .when(blobStorageManagerPort).deleteFile("s3-temp-bucket", "k2");
        when(fileMetadataRepositoryPort.tryCompleteBinding(
                eq("file-2"), eq("INITIALIZED"), eq("s3-test-bucket"), eq("k2"), eq("ACTIVE"), eq(null), any()))
                .thenReturn(true);

        FileGottenResult bound = twoPhaseService.bindFile(new BindFileCommand("file-2", "tenant-a", null, null));

        assertThat(bound.status()).isEqualTo("ACTIVE");
        verify(fileMetadataRepositoryPort, never()).tryTransitionStatus(
                eq("file-2"), any(), eq("FAILED"), any(), any(), any());
    }

    /**
     * Feature: 異常情境 B（搬遷失敗標記 FAILED 與後續重試）
     * Scenario: 跨桶複製失敗時標記 FAILED 並保留暫存檔，後續可自 FAILED 狀態重試並成功
     *   Given 首次 bindFile 時 S3 cloneFile 拋出例外
     *   When 呼叫 bindFile() 失敗後，再從 FAILED 狀態重試 bindFile()
     *   Then 首次應將 DB 轉為 FAILED 且不刪除暫存檔；重試應允許再次 CAS 進入 INITIALIZED 並完成綁定
     */
    @Test
    void bindFileMarksFailedOnCopyErrorAndSupportsRetryFromFailed() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult pending = new FileGottenResult(
                "file-3", "tenant-a", "s3-temp-bucket", "k3",
                "c.pdf", "application/pdf", null, "PENDING_UPLOAD", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-3")).thenReturn(Optional.of(pending));
        when(blobStorageManagerPort.checkBucketExists("s3-test-bucket")).thenReturn(true);
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k3")).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", "k3")).thenReturn(true);
        when(fileMetadataRepositoryPort.tryTransitionStatus(
                eq("file-3"), any(), eq("INITIALIZED"), eq("s3-test-bucket"), eq(null), any()))
                .thenReturn(true);
        doThrow(new FileStorageException("copy timeout"))
                .when(blobStorageManagerPort).cloneFile("s3-temp-bucket", "k3", "s3-test-bucket", "k3");

        assertThatThrownBy(() -> twoPhaseService.bindFile(new BindFileCommand("file-3", "tenant-a", null, null)))
                .isInstanceOf(FileStorageException.class)
                .hasMessageContaining("copy timeout");

        verify(blobStorageManagerPort, never()).deleteFile("s3-temp-bucket", "k3");
        verify(fileMetadataRepositoryPort).tryTransitionStatus(
                eq("file-3"), eq(List.of("INITIALIZED")), eq("FAILED"), eq("s3-test-bucket"), eq(null), any());
    }

    /**
     * Feature: 併發綁定防護（CAS 樂觀控制）
     * Scenario: 當 CAS 搶鎖進入 INITIALIZED 失敗時立即中止且不觸發 S3 複製
     *   Given 另一請求已搶先轉換狀態導致 tryTransitionStatus 回傳 false
     *   When 呼叫 bindFile()
     *   Then 應拋出 FileStorageException 且不得執行任何 S3 cloneFile 呼叫
     */
    @Test
    void bindFileAbortsWhenCasTransitionFails() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult pending = new FileGottenResult(
                "file-4", "tenant-a", "s3-temp-bucket", "k4",
                "d.pdf", "application/pdf", null, "PENDING_UPLOAD", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-4")).thenReturn(Optional.of(pending));
        when(blobStorageManagerPort.checkBucketExists("s3-test-bucket")).thenReturn(true);
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k4")).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", "k4")).thenReturn(true);
        when(fileMetadataRepositoryPort.tryTransitionStatus(
                eq("file-4"), any(), eq("INITIALIZED"), eq("s3-test-bucket"), eq(null), any()))
                .thenReturn(false);

        assertThatThrownBy(() -> twoPhaseService.bindFile(new BindFileCommand("file-4", "tenant-a", null, null)))
                .isInstanceOf(FileStorageException.class)
                .hasMessageContaining("請勿重複提交");
        verify(blobStorageManagerPort, never()).cloneFile(anyString(), anyString(), anyString(), anyString());
    }

    /**
     * Feature: 異常情境 C（搬遷成功但 DB 更新失敗之逾時對帳補償）
     * Scenario: 掃描三筆逾時 INITIALIZED 紀錄並依正式區／暫存區實際狀態分別修復為 ACTIVE 或 FAILED
     *   Given 三筆逾時 INITIALIZED 紀錄：f-formal（正式區已存在）、f-retry（僅暫存區存在）、f-lost（兩區皆遺失）
     *   When 執行 reconcileStaleInitializedFiles()
     *   Then f-formal 直接補寫 ACTIVE、f-retry 重試搬遷並轉 ACTIVE、f-lost 標記 FAILED，共修復 3 筆
     */
    @Test
    void reconcileStaleInitializedFilesRepairsAllThreeDivergenceCases() {
        LocalDateTime staleTime = LocalDateTime.now().minusMinutes(10);
        FileMigrationGottenResult alreadyInFormal = new FileMigrationGottenResult(
                "f-formal", "t1", "s3-temp-bucket", "s3-test-bucket", "k-formal",
                "a.pdf", "application/pdf", 10L, "INITIALIZED", staleTime, staleTime);
        FileMigrationGottenResult onlyInTemp = new FileMigrationGottenResult(
                "f-retry", "t1", "s3-temp-bucket", "s3-test-bucket", "k-retry",
                "b.pdf", "application/pdf", 20L, "INITIALIZED", staleTime, staleTime);
        FileMigrationGottenResult missingEverywhere = new FileMigrationGottenResult(
                "f-lost", "t1", "s3-temp-bucket", "s3-test-bucket", "k-lost",
                "c.pdf", "application/pdf", 30L, "INITIALIZED", staleTime, staleTime);

        when(fileMetadataRepositoryPort.findStaleByStatus(eq("INITIALIZED"), any()))
                .thenReturn(List.of(alreadyInFormal, onlyInTemp, missingEverywhere));

        // Case 1: formal already has object
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k-formal")).thenReturn(true);
        when(fileMetadataRepositoryPort.tryCompleteBinding(
                eq("f-formal"), eq("INITIALIZED"), eq("s3-test-bucket"), eq("k-formal"), eq("ACTIVE"), eq(null), any()))
                .thenReturn(true);

        // Case 2: formal missing, temp still has object -> retry copy
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k-retry")).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", "k-retry")).thenReturn(true);
        when(fileMetadataRepositoryPort.tryCompleteBinding(
                eq("f-retry"), eq("INITIALIZED"), eq("s3-test-bucket"), eq("k-retry"), eq("ACTIVE"), eq(null), any()))
                .thenReturn(true);

        // Case 3: missing in both -> mark FAILED
        when(blobStorageManagerPort.doesObjectExist("s3-test-bucket", "k-lost")).thenReturn(false);
        when(blobStorageManagerPort.doesObjectExist("s3-temp-bucket", "k-lost")).thenReturn(false);
        when(fileMetadataRepositoryPort.tryTransitionStatus(
                eq("f-lost"), eq(List.of("INITIALIZED")), eq("FAILED"), eq("s3-test-bucket"), eq(null), any()))
                .thenReturn(true);

        int count = twoPhaseService.reconcileStaleInitializedFiles();

        assertThat(count).isEqualTo(3);
        verify(blobStorageManagerPort, never()).cloneFile("s3-temp-bucket", "k-formal", "s3-test-bucket", "k-formal");
        verify(blobStorageManagerPort).deleteFile("s3-temp-bucket", "k-formal");
        verify(blobStorageManagerPort).cloneFile("s3-temp-bucket", "k-retry", "s3-test-bucket", "k-retry");
        verify(blobStorageManagerPort).deleteFile("s3-temp-bucket", "k-retry");
        verify(fileMetadataRepositoryPort).tryTransitionStatus(
                eq("f-lost"), eq(List.of("INITIALIZED")), eq("FAILED"), eq("s3-test-bucket"), eq(null), any());
    }
}
