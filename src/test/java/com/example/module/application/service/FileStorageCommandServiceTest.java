package com.example.module.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.module.application.command.CloneFileCommand;
import com.example.module.application.command.CompleteMultipartUploadCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.command.InitiateMultipartUploadCommand;
import com.example.module.application.command.StoreFileCommand;
import com.example.module.application.command.UploadFileContentCommand;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.exception.FileStorageException;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.port.out.MultipartUploadSessionRepositoryPort;
import com.example.module.application.port.out.ObjectKeyGeneratorPort;
import com.example.module.application.query.GetPresignedDownloadQuery;
import com.example.module.application.query.GetPresignedUploadPartQuery;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link FileStorageCommandService} UseCase 單元測試。
 * <p>
 * 涵蓋 Upload、Confirm、Delete、Clone、Presigned URL 與 Multipart Upload 全數命令 UseCase
 * 的正常與例外分支。
 */
@ExtendWith(MockitoExtension.class)
class FileStorageCommandServiceTest {

    @Mock
    private BlobStorageManagerPort blobStorageManagerPort;

    @Mock
    private FileMetadataRepositoryPort fileMetadataRepositoryPort;

    @Mock
    private MultipartUploadSessionRepositoryPort multipartSessionRepositoryPort;

    @Mock
    private ObjectKeyGeneratorPort objectKeyGeneratorPort;

    private FileStorageCommandService commandService;

    @BeforeEach
    void setUp() {
        commandService = new FileStorageCommandService(
                blobStorageManagerPort,
                fileMetadataRepositoryPort,
                multipartSessionRepositoryPort,
                objectKeyGeneratorPort,
                "s3-test-bucket");
    }

    /**
     * Feature: 單檔上傳 UseCase
     * Scenario: 未指定租戶與 Bucket 時自動套用 default 租戶與 yml 設定之 s3-test-bucket
     *   Given StoreFileCommand 未指定 tenantId 與 bucket，且系統已設定 s3.bucket=s3-test-bucket
     *   When 呼叫 uploadFile()
     *   Then 應使用 default 租戶與 s3-test-bucket 上傳至 S3 並保存狀態為 ACTIVE 的中繼資料
     */
    @Test
    void uploadFileUsesConfiguredBucketWhenOmittedAndPersistsActiveMetadata() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        StoreFileCommand command = new StoreFileCommand(
                null, null, "notes.txt", "text/plain", content.length,
                new ByteArrayInputStream(content));
        when(objectKeyGeneratorPort.generateKey(eq("default"), anyString(), eq("notes.txt"), any()))
                .thenReturn("default/2026/12/25/id_notes.txt");
        when(blobStorageManagerPort.uploadFile(eq("s3-test-bucket"), any(UploadFileContentCommand.class), eq(null),
                eq("default/2026/12/25/id_notes.txt")))
                .thenReturn("default/2026/12/25/id_notes.txt");
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        FileGottenResult result = commandService.uploadFile(command);

        assertThat(result.bucket()).isEqualTo("s3-test-bucket");
        assertThat(result.tenantId()).isEqualTo("default");
        assertThat(result.objectKey()).isEqualTo("default/2026/12/25/id_notes.txt");
        assertThat(result.status()).isEqualTo("ACTIVE");
    }

    /**
     * Feature: 單桶微服務固定 Bucket 上傳 UseCase
     * Scenario: 呼叫 uploadFileToDefaultBucket 保留呼叫端傳入之 tenantId 並強制固定使用 s3-test-bucket
     *   Given 一筆指定 tenantId="tenant-a" 且帶入其他 bucket 的 StoreFileCommand
     *   When 呼叫 uploadFileToDefaultBucket()
     *   Then 應保留 tenantId="tenant-a"，同時忽略命令內 bucket 固定導向 s3-test-bucket 並保存 ACTIVE 中繼資料
     */
    @Test
    void uploadFileToDefaultBucketRoutesDirectlyToConfiguredDefaultBucket() {
        byte[] content = "quick".getBytes(StandardCharsets.UTF_8);
        StoreFileCommand command = new StoreFileCommand(
                "tenant-a", "ignored-bucket", "quick.txt", "text/plain", content.length,
                new ByteArrayInputStream(content));
        when(objectKeyGeneratorPort.generateKey(eq("tenant-a"), anyString(), eq("quick.txt"), any()))
                .thenReturn("tenant-a/2026/12/25/id_quick.txt");
        when(blobStorageManagerPort.uploadFile(eq("s3-test-bucket"), any(UploadFileContentCommand.class), eq(null),
                eq("tenant-a/2026/12/25/id_quick.txt")))
                .thenReturn("tenant-a/2026/12/25/id_quick.txt");
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        FileGottenResult result = commandService.uploadFileToDefaultBucket(command);

        assertThat(result.tenantId()).isEqualTo("tenant-a");
        assertThat(result.bucket()).isEqualTo("s3-test-bucket");
        assertThat(result.status()).isEqualTo("ACTIVE");
    }

    /**
     * Feature: 預簽名上傳確認 UseCase
     * Scenario: S3 物件存在時將中繼資料由 PENDING_UPLOAD 更新為 ACTIVE；若尚未上傳則拋出例外
     *   Given 資料庫存在一筆 PENDING_UPLOAD 中繼資料
     *   When S3 doesObjectExist 回傳 true 並呼叫 confirmPresignedUpload()
     *   Then 狀態應更新為 ACTIVE 並寫入檔案大小；若 S3 不存在該物件則應拋出 FileStorageException
     */
    @Test
    void confirmPresignedUploadActivatesMetadataOrFailsWhenMissingInS3() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 25, 10, 0);
        FileGottenResult pending = new FileGottenResult(
                "file-1", "t1", "bucket-a", "t1/2026/12/25/file-1_a.pdf",
                "a.pdf", "application/pdf", null, "PENDING_UPLOAD", createdAt, createdAt);
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(pending));
        when(blobStorageManagerPort.doesObjectExist("bucket-a", pending.objectKey())).thenReturn(true);
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        FileGottenResult confirmed = commandService.confirmPresignedUpload("file-1", 2048L);
        assertThat(confirmed.status()).isEqualTo("ACTIVE");
        assertThat(confirmed.contentLength()).isEqualTo(2048L);

        when(blobStorageManagerPort.doesObjectExist("bucket-a", pending.objectKey())).thenReturn(false);
        assertThatThrownBy(() -> commandService.confirmPresignedUpload("file-1", 2048L))
                .isInstanceOf(FileStorageException.class)
                .hasMessageContaining("尚未找到");
    }

    /**
     * Feature: 刪除檔案 UseCase
     * Scenario: 刪除既有檔案應同步清除 S3 物件與中繼資料；找不到檔案時拋出 FileNotFoundException
     *   Given 資料庫存在 file-1 但不存在 missing-id
     *   When 呼叫 deleteFile()
     *   Then file-1 應依序刪除 S3 物件與資料庫紀錄，missing-id 應拋出 FileNotFoundException
     */
    @Test
    void deleteFileRemovesFromS3AndRepositoryOrThrowsNotFound() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult existing = new FileGottenResult(
                "file-1", "t1", "bucket-a", "key-1", "a.txt", "text/plain", 10L, "ACTIVE", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(existing));
        when(fileMetadataRepositoryPort.findByFileId("missing-id")).thenReturn(Optional.empty());

        commandService.deleteFile("file-1");

        verify(blobStorageManagerPort).deleteFile("bucket-a", "key-1");
        verify(fileMetadataRepositoryPort).deleteByFileId("file-1");
        assertThatThrownBy(() -> commandService.deleteFile("missing-id"))
                .isInstanceOf(FileNotFoundException.class);
    }

    /**
     * Feature: 複製檔案 UseCase
     * Scenario: 跨 Bucket 複製既有檔案並產生獨立的新檔案中繼資料
     *   Given 來源檔案 file-1 位於 bucket-a 且目標 bucket-b 已建立
     *   When 呼叫 cloneFile() 指定目標為 bucket-b 與新檔名 copy.pdf
     *   Then 應檢核目標 Bucket、執行 S3 複製並保存帶有新 fileId 的中繼資料
     */
    @Test
    void cloneFileCopiesInS3AndCreatesNewMetadata() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult source = new FileGottenResult(
                "file-1", "t1", "bucket-a", "src/key.pdf", "origin.pdf", "application/pdf", 500L, "ACTIVE", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(source));
        when(objectKeyGeneratorPort.generateKey(eq("t2"), anyString(), eq("copy.pdf"), any()))
                .thenReturn("t2/2026/12/25/new_copy.pdf");
        when(blobStorageManagerPort.checkBucketExists("bucket-b")).thenReturn(true);
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        FileGottenResult cloned = commandService.cloneFile(
                new CloneFileCommand("file-1", "t2", "bucket-b", "copy.pdf"));

        assertThat(cloned.fileId()).isNotEqualTo("file-1");
        assertThat(cloned.tenantId()).isEqualTo("t2");
        assertThat(cloned.bucket()).isEqualTo("bucket-b");
        assertThat(cloned.originalFileName()).isEqualTo("copy.pdf");
        verify(blobStorageManagerPort).checkBucketExists("bucket-b");
        verify(blobStorageManagerPort).cloneFile("bucket-a", "src/key.pdf", "bucket-b", "t2/2026/12/25/new_copy.pdf");
    }

    /**
     * Feature: 簽發預簽名上傳與下載 URL UseCase
     * Scenario: 申請預簽名上傳連結建立 PENDING_UPLOAD 紀錄，並為既有檔案簽發下載連結
     *   Given 有效的上傳與下載預簽名請求參數
     *   When 呼叫 generatePresignedUploadUrl() 與 generatePresignedDownloadUrl()
     *   Then 應分別回傳有效預簽名網址並保存對應 PENDING_UPLOAD 中繼資料
     */
    @Test
    void generatePresignedUploadAndDownloadUrlsWork() {
        when(objectKeyGeneratorPort.generateKey(eq("t1"), anyString(), eq("doc.md"), any()))
                .thenReturn("t1/2026/12/25/f_doc.md");
        when(blobStorageManagerPort.checkBucketExists("bucket-a")).thenReturn(true);
        when(blobStorageManagerPort.getPresignedUploadUrl("bucket-a", "t1/2026/12/25/f_doc.md", 10))
                .thenReturn("http://localhost:9000/signed-put");
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        PresignedUrlGottenResult uploadUrl = commandService.generatePresignedUploadUrl(
                new GeneratePresignedUploadCommand("t1", "bucket-a", "doc.md", "text/markdown", 10));
        assertThat(uploadUrl.url()).isEqualTo("http://localhost:9000/signed-put");

        ArgumentCaptor<FileGottenResult> savedCaptor = ArgumentCaptor.forClass(FileGottenResult.class);
        verify(fileMetadataRepositoryPort).save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().status()).isEqualTo("PENDING_UPLOAD");

        LocalDateTime now = LocalDateTime.now();
        FileGottenResult existing = new FileGottenResult(
                "file-9", "t1", "bucket-a", "k9", "doc.md", "text/markdown", 100L, "ACTIVE", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-9")).thenReturn(Optional.of(existing));
        when(blobStorageManagerPort.getPresignedDownloadUrl("bucket-a", "k9", "doc.md", "text/markdown", false, 15))
                .thenReturn("http://localhost:9000/signed-get");

        PresignedUrlGottenResult downloadUrl = commandService.generatePresignedDownloadUrl(
                new GetPresignedDownloadQuery("file-9", false, 15));
        assertThat(downloadUrl.url()).isEqualTo("http://localhost:9000/signed-get");
    }

    /**
     * Feature: 大檔案分段上傳 UseCase 全生命週期
     * Scenario: 初始化分段、簽發分段 URL、完成合併與阻擋對已完成工作階段重複操作
     *   Given 合法的大檔案分段上傳請求
     *   When 依序執行 initiateMultipartUpload、generatePresignedUploadPartUrl 與 completeMultipartUpload
     *   Then 工作階段狀態應由 INITIATED 轉為 COMPLETED 且中繼資料轉為 ACTIVE；已結束工作階段再操作應拋出例外
     */
    @Test
    void multipartUploadUseCaseManagesSessionLifecycleAndGuardsInvalidState() {
        when(objectKeyGeneratorPort.generateKey(eq("t1"), anyString(), eq("big.zip"), any()))
                .thenReturn("t1/2026/12/25/f_big.zip");
        when(blobStorageManagerPort.checkBucketExists("bucket-a")).thenReturn(true);
        when(blobStorageManagerPort.initiateMultipartUpload("bucket-a", "t1/2026/12/25/f_big.zip", "application/zip"))
                .thenReturn("up-123");
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(multipartSessionRepositoryPort.save(any(MultipartUploadGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        MultipartUploadGottenResult initiated = commandService.initiateMultipartUpload(
                new InitiateMultipartUploadCommand("t1", "bucket-a", "big.zip", "application/zip"));
        assertThat(initiated.uploadId()).isEqualTo("up-123");
        assertThat(initiated.status()).isEqualTo("INITIATED");

        when(multipartSessionRepositoryPort.findByUploadId("up-123")).thenReturn(Optional.of(initiated));
        when(blobStorageManagerPort.getPresignedUploadPartUrl("bucket-a", initiated.objectKey(), "up-123", 1, 20))
                .thenReturn("http://localhost:9000/part-1");

        PresignedUrlGottenResult partUrl = commandService.generatePresignedUploadPartUrl(
                new GetPresignedUploadPartQuery("up-123", 1, 20));
        assertThat(partUrl.url()).isEqualTo("http://localhost:9000/part-1");

        LocalDateTime now = LocalDateTime.now();
        FileGottenResult pendingMetadata = new FileGottenResult(
                initiated.fileId(), "t1", "bucket-a", initiated.objectKey(),
                "big.zip", "application/zip", null, "PENDING_UPLOAD", now, now);
        when(fileMetadataRepositoryPort.findByFileId(initiated.fileId())).thenReturn(Optional.of(pendingMetadata));

        MultipartUploadGottenResult completed = commandService.completeMultipartUpload(
                new CompleteMultipartUploadCommand("up-123", Map.of(1, "\"e1\""), 10485760L));
        assertThat(completed.status()).isEqualTo("COMPLETED");
        verify(blobStorageManagerPort).completeMultipartUpload(
                "bucket-a", initiated.objectKey(), "up-123", Map.of(1, "\"e1\""));

        when(multipartSessionRepositoryPort.findByUploadId("up-123")).thenReturn(Optional.of(completed));
        assertThatThrownBy(() -> commandService.abortMultipartUpload("up-123"))
                .isInstanceOf(FileStorageException.class)
                .hasMessageContaining("COMPLETED");

        when(multipartSessionRepositoryPort.findByUploadId("missing-up")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> commandService.generatePresignedUploadPartUrl(
                new GetPresignedUploadPartQuery("missing-up", 1, 15)))
                .isInstanceOf(FileNotFoundException.class);
    }

    /**
     * Feature: 分段上傳中止 UseCase
     * Scenario: 中止進行中的分段上傳工作階段
     *   Given 存在狀態為 INITIATED 的分段工作階段 up-abort
     *   When 呼叫 abortMultipartUpload("up-abort")
     *   Then 應呼叫 S3 abortMultipartUpload 並將工作階段與中繼資料更新為 ABORTED
     */
    @Test
    void abortMultipartUploadUpdatesSessionAndMetadataToAborted() {
        LocalDateTime now = LocalDateTime.now();
        MultipartUploadGottenResult initiated = new MultipartUploadGottenResult(
                "up-abort", "file-abort", "t1", "bucket-a", "k-abort", "v.mp4", "video/mp4", "INITIATED", now, now);
        FileGottenResult pendingMetadata = new FileGottenResult(
                "file-abort", "t1", "bucket-a", "k-abort", "v.mp4", "video/mp4", null, "PENDING_UPLOAD", now, now);
        when(multipartSessionRepositoryPort.findByUploadId("up-abort")).thenReturn(Optional.of(initiated));
        when(fileMetadataRepositoryPort.findByFileId("file-abort")).thenReturn(Optional.of(pendingMetadata));
        when(fileMetadataRepositoryPort.save(any(FileGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(multipartSessionRepositoryPort.save(any(MultipartUploadGottenResult.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        commandService.abortMultipartUpload("up-abort");

        verify(blobStorageManagerPort).abortMultipartUpload("bucket-a", "k-abort", "up-abort");
        ArgumentCaptor<MultipartUploadGottenResult> sessionCaptor =
                ArgumentCaptor.forClass(MultipartUploadGottenResult.class);
        verify(multipartSessionRepositoryPort).save(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().status()).isEqualTo("ABORTED");

        ArgumentCaptor<FileGottenResult> metaCaptor = ArgumentCaptor.forClass(FileGottenResult.class);
        verify(fileMetadataRepositoryPort).save(metaCaptor.capture());
        assertThat(metaCaptor.getValue().status()).isEqualTo("ABORTED");
    }
}
