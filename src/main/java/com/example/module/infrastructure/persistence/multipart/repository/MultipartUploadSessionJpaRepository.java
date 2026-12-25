package com.example.module.infrastructure.persistence.multipart.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.module.infrastructure.persistence.multipart.entity.MultipartUploadSessionEntity;

/**
 * 分段上傳工作階段 Spring Data JPA Repository (Infrastructure Layer)。
 */
public interface MultipartUploadSessionJpaRepository extends JpaRepository<MultipartUploadSessionEntity, String> {
}
