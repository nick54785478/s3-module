package com.example.module.infrastructure.adapter.persistence;

import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileMigrationGottenResult;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.infrastructure.persistence.object.entity.ObjectMetadataEntity;
import com.example.module.infrastructure.persistence.object.repository.ObjectMetadataJpaRepository;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 物件中繼資料儲存庫適配器 (Infrastructure Layer - Outbound Adapter)。
 * <p>
 * 實作 {@link FileMetadataRepositoryPort}，負責在純應用層 DTO（{@link FileGottenResult}、
 * {@link FileMigrationGottenResult}）與底層 JPA 實體（{@link ObjectMetadataEntity}）之間進行防腐層轉換，
 * 並封裝資料庫層級 CAS 狀態轉換與逾時搬遷查詢。
 */
@Component
@RequiredArgsConstructor
class ObjectMetadataRepositoryAdapter implements FileMetadataRepositoryPort {

    private final ObjectMetadataJpaRepository jpaRepository;

    @Override
    public FileGottenResult save(FileGottenResult metadata) {
        ObjectMetadataEntity entity = jpaRepository.findById(metadata.fileId())
                .map(existing -> applyUpdates(existing, metadata))
                .orElseGet(() -> toNewEntity(metadata));
        ObjectMetadataEntity saved = jpaRepository.save(entity);
        return toResult(saved);
    }

    @Override
    public Optional<FileGottenResult> findByFileId(String fileId) {
        return jpaRepository.findById(fileId).map(this::toResult);
    }

    @Override
    public void deleteByFileId(String fileId) {
        jpaRepository.deleteById(fileId);
    }

    @Override
    public boolean tryTransitionStatus(
            String fileId,
            Collection<String> expectedStatuses,
            String targetStatus,
            String targetBucket,
            Long contentLength,
            LocalDateTime updatedAt) {
        int updated = jpaRepository.tryTransitionStatus(
                fileId, expectedStatuses, targetStatus, targetBucket, contentLength, updatedAt);
        return updated > 0;
    }

    @Override
    public boolean tryCompleteBinding(
            String fileId,
            String expectedStatus,
            String formalBucket,
            String formalObjectKey,
            String activeStatus,
            Long contentLength,
            LocalDateTime updatedAt) {
        int updated = jpaRepository.tryCompleteBinding(
                fileId, expectedStatus, formalBucket, formalObjectKey, activeStatus, contentLength, updatedAt);
        return updated > 0;
    }

    @Override
    public List<FileMigrationGottenResult> findStaleByStatus(String status, LocalDateTime updatedBefore) {
        return jpaRepository.findByStatusAndUpdatedAtBefore(status, updatedBefore).stream()
                .map(this::toMigrationResult)
                .toList();
    }

    private ObjectMetadataEntity applyUpdates(ObjectMetadataEntity existing, FileGottenResult result) {
        existing.setTenantId(result.tenantId());
        existing.setBucket(result.bucket());
        existing.setObjectKey(result.objectKey());
        existing.setOriginalFileName(result.originalFileName());
        existing.setContentType(result.contentType());
        existing.setContentLength(result.contentLength());
        existing.setStatus(result.status());
        existing.setUpdatedAt(result.updatedAt());
        return existing;
    }

    private ObjectMetadataEntity toNewEntity(FileGottenResult result) {
        return ObjectMetadataEntity.builder()
                .fileId(result.fileId())
                .tenantId(result.tenantId())
                .bucket(result.bucket())
                .objectKey(result.objectKey())
                .originalFileName(result.originalFileName())
                .contentType(result.contentType())
                .contentLength(result.contentLength())
                .status(result.status())
                .createdAt(result.createdAt())
                .updatedAt(result.updatedAt())
                .build();
    }

    private FileGottenResult toResult(ObjectMetadataEntity entity) {
        return new FileGottenResult(
                entity.getFileId(),
                entity.getTenantId(),
                entity.getBucket(),
                entity.getObjectKey(),
                entity.getOriginalFileName(),
                entity.getContentType(),
                entity.getContentLength(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private FileMigrationGottenResult toMigrationResult(ObjectMetadataEntity entity) {
        return new FileMigrationGottenResult(
                entity.getFileId(),
                entity.getTenantId(),
                entity.getBucket(),
                entity.getTargetBucket(),
                entity.getObjectKey(),
                entity.getOriginalFileName(),
                entity.getContentType(),
                entity.getContentLength(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
