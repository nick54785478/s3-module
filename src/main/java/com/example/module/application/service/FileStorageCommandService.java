package com.example.module.application.service;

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
import com.example.module.application.port.in.CloneFileUseCase;
import com.example.module.application.port.in.DeleteFileUseCase;
import com.example.module.application.port.in.GeneratePresignedUrlUseCase;
import com.example.module.application.port.in.ManageMultipartUploadUseCase;
import com.example.module.application.port.in.UploadFileUseCase;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.port.out.MultipartUploadSessionRepositoryPort;
import com.example.module.application.port.out.ObjectKeyGeneratorPort;
import com.example.module.application.query.GetPresignedDownloadQuery;
import com.example.module.application.query.GetPresignedUploadPartQuery;
import com.example.module.application.status.FileLifecycleStatus;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 檔案儲存命令服務 (Application Layer - CQRS CommandService)。
 * <p>
 * 實作所有會變更 S3 儲存體或中繼資料狀態的 UseCase（單檔上傳、預簽名上傳初始化與確認、
 * 複製、刪除與大檔案分段上傳生命週期管理），協調 {@link BlobStorageManagerPort} 與中繼資料儲存庫。
 */
@Service
public class FileStorageCommandService implements
        UploadFileUseCase,
        DeleteFileUseCase,
        CloneFileUseCase,
        GeneratePresignedUrlUseCase,
        ManageMultipartUploadUseCase {

    private static final String DEFAULT_TENANT = "default";
    private static final String STATUS_ACTIVE = FileLifecycleStatus.ACTIVE.name();
    private static final String STATUS_PENDING_UPLOAD = FileLifecycleStatus.PENDING_UPLOAD.name();
    private static final String STATUS_INITIATED = "INITIATED";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_ABORTED = FileLifecycleStatus.ABORTED.name();

    private final BlobStorageManagerPort blobStorageManagerPort;
    private final FileMetadataRepositoryPort fileMetadataRepositoryPort;
    private final MultipartUploadSessionRepositoryPort multipartSessionRepositoryPort;
    private final ObjectKeyGeneratorPort objectKeyGeneratorPort;
    private final String defaultBucket;

    /**
     * 建構檔案儲存命令服務。
     *
     * @param blobStorageManagerPort         底層 S3 儲存 Outbound Port
     * @param fileMetadataRepositoryPort     檔案中繼資料儲存庫 Outbound Port
     * @param multipartSessionRepositoryPort 分段上傳工作階段儲存庫 Outbound Port
     * @param objectKeyGeneratorPort         物件鍵值產生器 Outbound Port
     * @param defaultBucket                  於 Application Service 注入之預設 Bucket（對應 {@code s3.default-bucket}，須先手動建立）
     */
    public FileStorageCommandService(
            BlobStorageManagerPort blobStorageManagerPort,
            FileMetadataRepositoryPort fileMetadataRepositoryPort,
            MultipartUploadSessionRepositoryPort multipartSessionRepositoryPort,
            ObjectKeyGeneratorPort objectKeyGeneratorPort,
            @Value("${s3.default-bucket:s3-test-bucket}") String defaultBucket) {
        this.blobStorageManagerPort = blobStorageManagerPort;
        this.fileMetadataRepositoryPort = fileMetadataRepositoryPort;
        this.multipartSessionRepositoryPort = multipartSessionRepositoryPort;
        this.objectKeyGeneratorPort = objectKeyGeneratorPort;
        this.defaultBucket = defaultBucket;
    }

    @Override
    @Transactional
    public FileGottenResult uploadFile(StoreFileCommand command) {
        String tenantId = resolveTenant(command.tenantId());
        String bucket = requireBucket(command.bucket());
        String fileId = generateFileId();
        LocalDateTime now = LocalDateTime.now();
        String objectKey = objectKeyGeneratorPort.generateKey(tenantId, fileId, command.originalFileName(), now);

        UploadFileContentCommand uploadCommand = new UploadFileContentCommand(
                command.content(),
                command.contentLength(),
                command.originalFileName(),
                command.contentType());
        String storedKey = blobStorageManagerPort.uploadFile(bucket, uploadCommand, null, objectKey);

        FileGottenResult metadata = new FileGottenResult(
                fileId,
                tenantId,
                bucket,
                storedKey,
                command.originalFileName(),
                command.contentType(),
                command.contentLength(),
                STATUS_ACTIVE,
                now,
                now);
        return fileMetadataRepositoryPort.save(metadata);
    }

    @Override
    @Transactional
    public FileGottenResult uploadFileToDefaultBucket(StoreFileCommand command) {
        StoreFileCommand defaultCommand = new StoreFileCommand(
                command.tenantId(),
                requireBucket(null),
                command.originalFileName(),
                command.contentType(),
                command.contentLength(),
                command.content());
        return uploadFile(defaultCommand);
    }

    @Override
    @Transactional
    public FileGottenResult confirmPresignedUpload(String fileId, Long contentLength) {
        FileGottenResult existing = findMetadataOrThrow(fileId);
        if (!blobStorageManagerPort.doesObjectExist(existing.bucket(), existing.objectKey())) {
            throw new FileStorageException(
                    String.format("S3 儲存體尚未找到對應上傳檔案: %s/%s", existing.bucket(), existing.objectKey()));
        }

        FileGottenResult confirmed = new FileGottenResult(
                existing.fileId(),
                existing.tenantId(),
                existing.bucket(),
                existing.objectKey(),
                existing.originalFileName(),
                existing.contentType(),
                contentLength != null ? contentLength : existing.contentLength(),
                STATUS_ACTIVE,
                existing.createdAt(),
                LocalDateTime.now());
        return fileMetadataRepositoryPort.save(confirmed);
    }

    @Override
    @Transactional
    public void deleteFile(String fileId) {
        FileGottenResult existing = findMetadataOrThrow(fileId);
        blobStorageManagerPort.deleteFile(existing.bucket(), existing.objectKey());
        fileMetadataRepositoryPort.deleteByFileId(fileId);
    }

    @Override
    @Transactional
    public FileGottenResult cloneFile(CloneFileCommand command) {
        FileGottenResult source = findMetadataOrThrow(command.sourceFileId());
        String targetTenant = isNotBlank(command.targetTenantId()) ? command.targetTenantId().trim() : source.tenantId();
        String targetBucket = isNotBlank(command.targetBucket()) ? command.targetBucket().trim() : source.bucket();
        String targetFileName = isNotBlank(command.targetFileName())
                ? command.targetFileName().trim()
                : source.originalFileName();

        String newFileId = generateFileId();
        LocalDateTime now = LocalDateTime.now();
        String targetKey = objectKeyGeneratorPort.generateKey(targetTenant, newFileId, targetFileName, now);

        ensureBucketExists(targetBucket);
        blobStorageManagerPort.cloneFile(source.bucket(), source.objectKey(), targetBucket, targetKey);

        FileGottenResult cloned = new FileGottenResult(
                newFileId,
                targetTenant,
                targetBucket,
                targetKey,
                targetFileName,
                source.contentType(),
                source.contentLength(),
                STATUS_ACTIVE,
                now,
                now);
        return fileMetadataRepositoryPort.save(cloned);
    }

    @Override
    @Transactional
    public PresignedUrlGottenResult generatePresignedUploadUrl(GeneratePresignedUploadCommand command) {
        String tenantId = resolveTenant(command.tenantId());
        String bucket = requireBucket(command.bucket());
        String fileId = generateFileId();
        LocalDateTime now = LocalDateTime.now();
        String objectKey = objectKeyGeneratorPort.generateKey(tenantId, fileId, command.originalFileName(), now);

        ensureBucketExists(bucket);
        String url = blobStorageManagerPort.getPresignedUploadUrl(bucket, objectKey, command.expiryMinutes());

        FileGottenResult pendingMetadata = new FileGottenResult(
                fileId,
                tenantId,
                bucket,
                objectKey,
                command.originalFileName(),
                command.contentType(),
                null,
                STATUS_PENDING_UPLOAD,
                now,
                now);
        fileMetadataRepositoryPort.save(pendingMetadata);

        return new PresignedUrlGottenResult(fileId, bucket, objectKey, url, command.expiryMinutes());
    }

    @Override
    @Transactional(readOnly = true)
    public PresignedUrlGottenResult generatePresignedDownloadUrl(GetPresignedDownloadQuery query) {
        FileGottenResult metadata = findMetadataOrThrow(query.fileId());
        String url = blobStorageManagerPort.getPresignedDownloadUrl(
                metadata.bucket(),
                metadata.objectKey(),
                metadata.originalFileName(),
                metadata.contentType(),
                query.download(),
                query.expiryMinutes());
        return new PresignedUrlGottenResult(
                metadata.fileId(),
                metadata.bucket(),
                metadata.objectKey(),
                url,
                query.expiryMinutes());
    }

    @Override
    @Transactional
    public MultipartUploadGottenResult initiateMultipartUpload(InitiateMultipartUploadCommand command) {
        String tenantId = resolveTenant(command.tenantId());
        String bucket = requireBucket(command.bucket());
        String fileId = generateFileId();
        LocalDateTime now = LocalDateTime.now();
        String objectKey = objectKeyGeneratorPort.generateKey(tenantId, fileId, command.originalFileName(), now);

        ensureBucketExists(bucket);
        String uploadId = blobStorageManagerPort.initiateMultipartUpload(bucket, objectKey, command.contentType());

        FileGottenResult pendingMetadata = new FileGottenResult(
                fileId,
                tenantId,
                bucket,
                objectKey,
                command.originalFileName(),
                command.contentType(),
                null,
                STATUS_PENDING_UPLOAD,
                now,
                now);
        fileMetadataRepositoryPort.save(pendingMetadata);

        MultipartUploadGottenResult session = new MultipartUploadGottenResult(
                uploadId,
                fileId,
                tenantId,
                bucket,
                objectKey,
                command.originalFileName(),
                command.contentType(),
                STATUS_INITIATED,
                now,
                now);
        return multipartSessionRepositoryPort.save(session);
    }

    @Override
    @Transactional(readOnly = true)
    public PresignedUrlGottenResult generatePresignedUploadPartUrl(GetPresignedUploadPartQuery query) {
        MultipartUploadGottenResult session = findInitiatedSessionOrThrow(query.uploadId());
        String url = blobStorageManagerPort.getPresignedUploadPartUrl(
                session.bucket(),
                session.objectKey(),
                session.uploadId(),
                query.partNumber(),
                query.expiryMinutes());
        return new PresignedUrlGottenResult(
                session.fileId(),
                session.bucket(),
                session.objectKey(),
                url,
                query.expiryMinutes());
    }

    @Override
    @Transactional
    public MultipartUploadGottenResult completeMultipartUpload(CompleteMultipartUploadCommand command) {
        MultipartUploadGottenResult session = findInitiatedSessionOrThrow(command.uploadId());
        blobStorageManagerPort.completeMultipartUpload(
                session.bucket(),
                session.objectKey(),
                session.uploadId(),
                command.partETags());

        LocalDateTime now = LocalDateTime.now();
        fileMetadataRepositoryPort.findByFileId(session.fileId()).ifPresent(existing -> {
            FileGottenResult activeMetadata = new FileGottenResult(
                    existing.fileId(),
                    existing.tenantId(),
                    existing.bucket(),
                    existing.objectKey(),
                    existing.originalFileName(),
                    existing.contentType(),
                    command.contentLength() != null ? command.contentLength() : existing.contentLength(),
                    STATUS_ACTIVE,
                    existing.createdAt(),
                    now);
            fileMetadataRepositoryPort.save(activeMetadata);
        });

        MultipartUploadGottenResult completedSession = new MultipartUploadGottenResult(
                session.uploadId(),
                session.fileId(),
                session.tenantId(),
                session.bucket(),
                session.objectKey(),
                session.originalFileName(),
                session.contentType(),
                STATUS_COMPLETED,
                session.createdAt(),
                now);
        return multipartSessionRepositoryPort.save(completedSession);
    }

    @Override
    @Transactional
    public void abortMultipartUpload(String uploadId) {
        MultipartUploadGottenResult session = findInitiatedSessionOrThrow(uploadId);
        blobStorageManagerPort.abortMultipartUpload(session.bucket(), session.objectKey(), session.uploadId());

        LocalDateTime now = LocalDateTime.now();
        fileMetadataRepositoryPort.findByFileId(session.fileId()).ifPresent(existing -> {
            FileGottenResult abortedMetadata = new FileGottenResult(
                    existing.fileId(),
                    existing.tenantId(),
                    existing.bucket(),
                    existing.objectKey(),
                    existing.originalFileName(),
                    existing.contentType(),
                    existing.contentLength(),
                    STATUS_ABORTED,
                    existing.createdAt(),
                    now);
            fileMetadataRepositoryPort.save(abortedMetadata);
        });

        MultipartUploadGottenResult abortedSession = new MultipartUploadGottenResult(
                session.uploadId(),
                session.fileId(),
                session.tenantId(),
                session.bucket(),
                session.objectKey(),
                session.originalFileName(),
                session.contentType(),
                STATUS_ABORTED,
                session.createdAt(),
                now);
        multipartSessionRepositoryPort.save(abortedSession);
    }

    private FileGottenResult findMetadataOrThrow(String fileId) {
        return fileMetadataRepositoryPort.findByFileId(fileId)
                .orElseThrow(() -> new FileNotFoundException("找不到指定的檔案中繼資料: " + fileId));
    }

    private MultipartUploadGottenResult findInitiatedSessionOrThrow(String uploadId) {
        MultipartUploadGottenResult session = multipartSessionRepositoryPort.findByUploadId(uploadId)
                .orElseThrow(() -> new FileNotFoundException("找不到指定的分段上傳工作階段: " + uploadId));
        if (!STATUS_INITIATED.equals(session.status())) {
            throw new FileStorageException(
                    String.format("分段上傳工作階段 [%s] 目前狀態為 [%s]，無法執行此操作", uploadId, session.status()));
        }
        return session;
    }

    private String resolveTenant(String tenantId) {
        return isNotBlank(tenantId) ? tenantId.trim() : DEFAULT_TENANT;
    }

    private String requireBucket(String bucket) {
        if (isNotBlank(bucket)) {
            return bucket.trim();
        }
        if (isNotBlank(defaultBucket)) {
            return defaultBucket.trim();
        }
        throw new IllegalArgumentException("目標 Bucket 名稱不可為空，請明確指定已建立之 Bucket");
    }

    private void ensureBucketExists(String bucket) {
        if (!blobStorageManagerPort.checkBucketExists(bucket)) {
            throw new FileStorageException("目標 Bucket 不存在，請先於物件儲存服務手動建立: " + bucket);
        }
    }

    private String generateFileId() {
        return UUID.randomUUID().toString();
    }

    private boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
