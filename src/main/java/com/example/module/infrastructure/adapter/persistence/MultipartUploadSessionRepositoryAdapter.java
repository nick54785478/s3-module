package com.example.module.infrastructure.adapter.persistence;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.port.out.MultipartUploadSessionRepositoryPort;
import com.example.module.infrastructure.persistence.multipart.entity.MultipartUploadSessionEntity;
import com.example.module.infrastructure.persistence.multipart.repository.MultipartUploadSessionJpaRepository;

/**
 * 分段上傳工作階段儲存庫適配器 (Infrastructure Layer - Outbound Adapter)。
 * <p>
 * 實作 {@link MultipartUploadSessionRepositoryPort}，負責於應用層
 * DTO（{@link MultipartUploadGottenResult}）
 * 與底層 JPA 實體（{@link MultipartUploadSessionEntity}）之間進行防腐層轉換。
 */
@Component
@RequiredArgsConstructor
class MultipartUploadSessionRepositoryAdapter implements MultipartUploadSessionRepositoryPort {

    private final MultipartUploadSessionJpaRepository jpaRepository;

    @Override
    public MultipartUploadGottenResult save(MultipartUploadGottenResult session) {
        MultipartUploadSessionEntity entity = toEntity(session);
        MultipartUploadSessionEntity saved = jpaRepository.save(entity);
        return toResult(saved);
    }

    @Override
    public Optional<MultipartUploadGottenResult> findByUploadId(String uploadId) {
        return jpaRepository.findById(uploadId).map(this::toResult);
    }

    private MultipartUploadSessionEntity toEntity(MultipartUploadGottenResult result) {
        return MultipartUploadSessionEntity.builder()
                .uploadId(result.uploadId())
                .fileId(result.fileId())
                .tenantId(result.tenantId())
                .bucket(result.bucket())
                .objectKey(result.objectKey())
                .originalFileName(result.originalFileName())
                .contentType(result.contentType())
                .status(result.status())
                .createdAt(result.createdAt())
                .updatedAt(result.updatedAt())
                .build();
    }

    private MultipartUploadGottenResult toResult(MultipartUploadSessionEntity entity) {
        return new MultipartUploadGottenResult(
                entity.getUploadId(),
                entity.getFileId(),
                entity.getTenantId(),
                entity.getBucket(),
                entity.getObjectKey(),
                entity.getOriginalFileName(),
                entity.getContentType(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
