package com.example.module.application.service;

import com.example.module.application.command.BindFileCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileMigrationGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.exception.FileStorageException;
import com.example.module.application.port.in.BindFileUseCase;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.port.out.ObjectKeyGeneratorPort;
import com.example.module.application.status.FileLifecycleStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 兩段式檔案上傳命令服務 (Application Layer - CQRS CommandService)。
 * <p>
 * 實作 {@link BindFileUseCase}，負責編排「暫存區預上傳（Staging Bucket）→ 跨桶搬遷晉升（Formal Bucket）
 * → 逾時狀態對帳補償（Reconciliation）」全流程。
 * <p>
 * <b>交易邊界設計原則：</b>本服務刻意不於類別或方法上宣告大範圍 {@code @Transactional}，
 * 而是透過 {@link TransactionOperations} 明確拆分為三段式短交易（TX1 寫入 {@code INITIALIZED} →
 * 交易外執行 S3 跨桶 {@code Copy + Delete} → TX2 寫入 {@code ACTIVE} 或 {@code FAILED}），
 * 避免長時間佔用資料庫連線池。
 */
@Slf4j
@Service
public class TwoPhaseFileUploadCommandService implements BindFileUseCase {

    private static final String DEFAULT_TENANT = "default";
    private static final List<String> BINDABLE_STATUSES = List.of(
            FileLifecycleStatus.PENDING_UPLOAD.name(),
            FileLifecycleStatus.FAILED.name());
    private static final List<String> INITIALIZED_ONLY = List.of(
            FileLifecycleStatus.INITIALIZED.name());

    private final BlobStorageManagerPort blobStorageManagerPort;
    private final FileMetadataRepositoryPort fileMetadataRepositoryPort;
    private final ObjectKeyGeneratorPort objectKeyGeneratorPort;
    private final TransactionOperations transactionOperations;
    private final String tempBucket;
    private final String formalBucket;
    private final long staleThresholdMinutes;

    /**
     * 建構兩段式檔案上傳命令服務。
     *
     * @param blobStorageManagerPort     底層 S3 儲存 Outbound Port
     * @param fileMetadataRepositoryPort 檔案中繼資料儲存庫 Outbound Port
     * @param objectKeyGeneratorPort     物件鍵值產生器 Outbound Port
     * @param transactionOperations      短交易執行樣板（確保 S3 跨桶 I/O 不佔用 DB 交易連線）
     * @param tempBucket                 暫存區 Bucket 名稱（對應 {@code s3.temp-bucket}，僅注入於 Application Service）
     * @param formalBucket               正式區 Bucket 名稱（對應 {@code s3.formal-bucket}，僅注入於 Application Service）
     * @param staleThresholdMinutes      {@code INITIALIZED} 狀態判定為卡死逾時的分鐘門檻
     */
    public TwoPhaseFileUploadCommandService(
            BlobStorageManagerPort blobStorageManagerPort,
            FileMetadataRepositoryPort fileMetadataRepositoryPort,
            ObjectKeyGeneratorPort objectKeyGeneratorPort,
            TransactionOperations transactionOperations,
            @Value("${s3.temp-bucket:s3-temp-bucket}") String tempBucket,
            @Value("${s3.formal-bucket:s3-test-bucket}") String formalBucket,
            @Value("${s3.reconciliation.stale-threshold-minutes:5}") long staleThresholdMinutes) {
        this.blobStorageManagerPort = blobStorageManagerPort;
        this.fileMetadataRepositoryPort = fileMetadataRepositoryPort;
        this.objectKeyGeneratorPort = objectKeyGeneratorPort;
        this.transactionOperations = transactionOperations;
        this.tempBucket = tempBucket;
        this.formalBucket = formalBucket;
        this.staleThresholdMinutes = staleThresholdMinutes;
    }

    @Override
    public PresignedUrlGottenResult generateStagingPresignedUploadUrl(GeneratePresignedUploadCommand command) {
        String tenantId = resolveTenant(command.tenantId());
        String resolvedTempBucket = requireConfiguredBucket(tempBucket, "暫存區 Bucket (s3.temp-bucket)");
        String fileId = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
        String objectKey = objectKeyGeneratorPort.generateKey(tenantId, fileId, command.originalFileName(), now);

        ensureBucketExists(resolvedTempBucket);
        String url = blobStorageManagerPort.getPresignedUploadUrl(resolvedTempBucket, objectKey, command.expiryMinutes());

        FileGottenResult pendingMetadata = new FileGottenResult(
                fileId,
                tenantId,
                resolvedTempBucket,
                objectKey,
                command.originalFileName(),
                command.contentType(),
                null,
                FileLifecycleStatus.PENDING_UPLOAD.name(),
                now,
                now);
        transactionOperations.executeWithoutResult(status -> fileMetadataRepositoryPort.save(pendingMetadata));

        return new PresignedUrlGottenResult(fileId, resolvedTempBucket, objectKey, url, command.expiryMinutes());
    }

    @Override
    public FileGottenResult bindFile(BindFileCommand command) {
        if (command == null || !isNotBlank(command.fileId())) {
            throw new IllegalArgumentException("fileId 不可為空");
        }
        FileGottenResult existing = findMetadataOrThrow(command.fileId().trim());

        // 防範 IDOR：若呼叫端傳入租戶識別碼，須嚴格比對歸屬權
        if (isNotBlank(command.tenantId()) && !command.tenantId().trim().equals(existing.tenantId())) {
            throw new IllegalArgumentException("無權綁定其他租戶的暫存檔案: " + existing.fileId());
        }

        String targetFormalBucket = resolveFormalBucket(command.targetBucket());
        FileLifecycleStatus currentStatus = FileLifecycleStatus.fromValue(existing.status());

        // 冪等處理：若已完成綁定且位於相同正式區 Bucket，直接回傳既有中繼資料
        if (currentStatus == FileLifecycleStatus.ACTIVE) {
            if (targetFormalBucket.equals(existing.bucket())) {
                return existing;
            }
            throw new FileStorageException(String.format(
                    "檔案 [%s] 已綁定至正式區 Bucket [%s]，無法重複變更至 [%s]",
                    existing.fileId(), existing.bucket(), targetFormalBucket));
        }

        if (!currentStatus.canTransitionTo(FileLifecycleStatus.INITIALIZED)) {
            throw new FileStorageException(String.format(
                    "檔案 [%s] 目前狀態為 [%s]，不允許執行綁定搬遷", existing.fileId(), currentStatus));
        }

        // 交易外先行檢核目標 Bucket 與來源／目標物件存在性，避免無效寫入 DB
        ensureBucketExists(targetFormalBucket);
        boolean formalAlreadyExists = blobStorageManagerPort.doesObjectExist(targetFormalBucket, existing.objectKey());
        if (!formalAlreadyExists && !blobStorageManagerPort.doesObjectExist(existing.bucket(), existing.objectKey())) {
            throw new FileStorageException(String.format(
                    "暫存區尚未找到對應上傳檔案，無法執行綁定: %s/%s", existing.bucket(), existing.objectKey()));
        }

        // TX1：原子性 CAS 進入 INITIALIZED 狀態，記錄目標正式 Bucket 供異常對帳使用
        LocalDateTime initTime = LocalDateTime.now();
        Boolean transitioned = transactionOperations.execute(status -> fileMetadataRepositoryPort.tryTransitionStatus(
                existing.fileId(),
                BINDABLE_STATUSES,
                FileLifecycleStatus.INITIALIZED.name(),
                targetFormalBucket,
                command.contentLength(),
                initTime));
        if (!Boolean.TRUE.equals(transitioned)) {
            throw new FileStorageException(String.format(
                    "檔案 [%s] 目前正由其他請求處理中或狀態已變更，請勿重複提交", existing.fileId()));
        }

        // 交易外執行跨桶搬遷（Copy -> Best-Effort Delete）
        try {
            migrateObjectToFormalBucket(existing.bucket(), targetFormalBucket, existing.objectKey(), formalAlreadyExists);
        } catch (RuntimeException ex) {
            // 情境 B：搬遷失敗，於獨立短交易標記 FAILED 並保留暫存檔供排查或重試
            transactionOperations.executeWithoutResult(status -> fileMetadataRepositoryPort.tryTransitionStatus(
                    existing.fileId(),
                    INITIALIZED_ONLY,
                    FileLifecycleStatus.FAILED.name(),
                    targetFormalBucket,
                    null,
                    LocalDateTime.now()));
            if (ex instanceof FileStorageException fileStorageException) {
                throw fileStorageException;
            }
            throw new FileStorageException(
                    String.format("檔案 [%s] 跨桶搬遷失敗: %s", existing.fileId(), ex.getMessage()), ex);
        }

        // TX2：搬遷成功，原子性寫回正式區 Bucket 並將狀態推進為 ACTIVE
        LocalDateTime completeTime = LocalDateTime.now();
        Boolean completed = transactionOperations.execute(status -> fileMetadataRepositoryPort.tryCompleteBinding(
                existing.fileId(),
                FileLifecycleStatus.INITIALIZED.name(),
                targetFormalBucket,
                existing.objectKey(),
                FileLifecycleStatus.ACTIVE.name(),
                command.contentLength(),
                completeTime));
        if (!Boolean.TRUE.equals(completed)) {
            log.warn("檔案 [{}] 完成搬遷後 CAS 更新 ACTIVE 未命中（可能已由補償排程搶先修復）", existing.fileId());
        }
        return findMetadataOrThrow(existing.fileId());
    }

    @Override
    public int reconcileStaleInitializedFiles() {
        LocalDateTime threshold = LocalDateTime.now().minusMinutes(Math.max(1L, staleThresholdMinutes));
        List<FileMigrationGottenResult> staleFiles = fileMetadataRepositoryPort.findStaleByStatus(
                FileLifecycleStatus.INITIALIZED.name(), threshold);
        if (staleFiles.isEmpty()) {
            return 0;
        }

        int reconciledCount = 0;
        for (FileMigrationGottenResult record : staleFiles) {
            try {
                if (reconcileSingleRecord(record)) {
                    reconciledCount++;
                }
            } catch (RuntimeException ex) {
                log.error("對帳修復逾時 INITIALIZED 檔案 [{}] 時發生未預期錯誤，留待下次排程重試",
                        record.fileId(), ex);
            }
        }
        log.info("逾時 INITIALIZED 檔案對帳完成：掃描 {} 筆，成功修復 {} 筆", staleFiles.size(), reconciledCount);
        return reconciledCount;
    }

    private boolean reconcileSingleRecord(FileMigrationGottenResult record) {
        String targetFormalBucket = isNotBlank(record.targetBucket())
                ? record.targetBucket().trim()
                : resolveFormalBucket(null);

        // 1. 先核對正式區是否已有檔案（情境 C：搬遷成功但 DB 更新失敗）
        if (blobStorageManagerPort.doesObjectExist(targetFormalBucket, record.objectKey())) {
            deleteTempObjectBestEffort(record.sourceBucket(), targetFormalBucket, record.objectKey());
            return completeBindingInTransaction(record.fileId(), targetFormalBucket, record.objectKey(), null);
        }

        // 2. 正式區尚無檔案，但暫存區仍有檔案 -> 冪等重試跨桶搬遷
        if (blobStorageManagerPort.doesObjectExist(record.sourceBucket(), record.objectKey())) {
            try {
                migrateObjectToFormalBucket(record.sourceBucket(), targetFormalBucket, record.objectKey(), false);
                return completeBindingInTransaction(record.fileId(), targetFormalBucket, record.objectKey(), null);
            } catch (RuntimeException ex) {
                log.warn("補償任務重試搬遷檔案 [{}] 失敗，轉標記為 FAILED: {}", record.fileId(), ex.getMessage());
                return markFailedInTransaction(record.fileId(), targetFormalBucket);
            }
        }

        // 3. 正式區與暫存區均無檔案 -> 標記 FAILED
        log.warn("補償任務核對檔案 [{}] 於正式區 [{}] 與暫存區 [{}] 均不存在，標記為 FAILED",
                record.fileId(), targetFormalBucket, record.sourceBucket());
        return markFailedInTransaction(record.fileId(), targetFormalBucket);
    }

    private void migrateObjectToFormalBucket(
            String sourceBucket,
            String targetFormalBucket,
            String objectKey,
            boolean formalAlreadyExists) {
        if (sourceBucket.equals(targetFormalBucket)) {
            return;
        }
        if (!formalAlreadyExists) {
            blobStorageManagerPort.cloneFile(sourceBucket, objectKey, targetFormalBucket, objectKey);
        }
        deleteTempObjectBestEffort(sourceBucket, targetFormalBucket, objectKey);
    }

    private void deleteTempObjectBestEffort(String sourceBucket, String targetFormalBucket, String objectKey) {
        if (sourceBucket.equals(targetFormalBucket)) {
            return;
        }
        try {
            blobStorageManagerPort.deleteFile(sourceBucket, objectKey);
        } catch (RuntimeException ex) {
            // 複製成功即視同搬遷成功；刪除暫存檔失敗由 Temp Bucket Lifecycle Policy 兜底回收
            log.warn("搬遷後刪除暫存檔失敗（不影響綁定成功，交由 Temp Bucket Lifecycle Policy 清理）: {}/{}",
                    sourceBucket, objectKey, ex);
        }
    }

    private boolean completeBindingInTransaction(
            String fileId,
            String formalBucket,
            String objectKey,
            Long contentLength) {
        Boolean updated = transactionOperations.execute(status -> fileMetadataRepositoryPort.tryCompleteBinding(
                fileId,
                FileLifecycleStatus.INITIALIZED.name(),
                formalBucket,
                objectKey,
                FileLifecycleStatus.ACTIVE.name(),
                contentLength,
                LocalDateTime.now()));
        return Boolean.TRUE.equals(updated);
    }

    private boolean markFailedInTransaction(String fileId, String targetFormalBucket) {
        Boolean updated = transactionOperations.execute(status -> fileMetadataRepositoryPort.tryTransitionStatus(
                fileId,
                INITIALIZED_ONLY,
                FileLifecycleStatus.FAILED.name(),
                targetFormalBucket,
                null,
                LocalDateTime.now()));
        return Boolean.TRUE.equals(updated);
    }

    private FileGottenResult findMetadataOrThrow(String fileId) {
        return fileMetadataRepositoryPort.findByFileId(fileId)
                .orElseThrow(() -> new FileNotFoundException("找不到指定的檔案中繼資料: " + fileId));
    }

    private String resolveTenant(String tenantId) {
        return isNotBlank(tenantId) ? tenantId.trim() : DEFAULT_TENANT;
    }

    private String resolveFormalBucket(String requestedBucket) {
        if (isNotBlank(requestedBucket)) {
            return requestedBucket.trim();
        }
        return requireConfiguredBucket(formalBucket, "正式區 Bucket (s3.formal-bucket)");
    }

    private String requireConfiguredBucket(String configuredBucket, String label) {
        if (isNotBlank(configuredBucket)) {
            return configuredBucket.trim();
        }
        throw new IllegalArgumentException(label + " 未設定，請確認組態或明確指定目標 Bucket");
    }

    private void ensureBucketExists(String bucket) {
        if (!blobStorageManagerPort.checkBucketExists(bucket)) {
            throw new FileStorageException("目標 Bucket 不存在，請先於物件儲存服務手動建立: " + bucket);
        }
    }

    private boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
