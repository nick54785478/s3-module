package com.example.module.infrastructure.helper;

import java.util.concurrent.CompletableFuture;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import com.example.module.application.exception.FileStorageException;
import com.example.module.config.config.AsyncExecutorConfig;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

/**
 * S3 非同步檔案操作輔助元件 (Infrastructure Layer)。
 * <p>
 * 透過獨立的 {@value AsyncExecutorConfig#S3_ASYNC_EXECUTOR} 執行緒池執行非同步複製與刪除作業，
 * 供 {@code S3BlobStorageManagerAdapter} 進行高併發批次操作調度。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class S3AsyncFileHelper {

    private final S3Client s3Client;

    /**
     * 於指定 Bucket 內非同步複製單一物件。
     *
     * @param bucket       Bucket 名稱
     * @param sourceObject 來源物件 Key
     * @param targetObject 目標物件 Key
     * @return 非同步執行結果的 {@link CompletableFuture}
     */
    @Async(AsyncExecutorConfig.S3_ASYNC_EXECUTOR)
    public CompletableFuture<Void> cloneFileAsynchronously(String bucket, String sourceObject, String targetObject) {
        try {
            CopyObjectRequest request = CopyObjectRequest.builder()
                    .sourceBucket(bucket)
                    .sourceKey(sourceObject)
                    .destinationBucket(bucket)
                    .destinationKey(targetObject)
                    .build();
            s3Client.copyObject(request);
            log.debug("非同步複製完成: {}/{} -> {}/{}", bucket, sourceObject, bucket, targetObject);
            return CompletableFuture.completedFuture(null);
        } catch (Exception e) {
            log.error("非同步複製失敗: {}/{} -> {}/{}", bucket, sourceObject, bucket, targetObject, e);
            return CompletableFuture.failedFuture(
                    new FileStorageException("非同步複製檔案失敗: " + sourceObject + " -> " + targetObject, e));
        }
    }

    /**
     * 非同步刪除單一物件。
     *
     * @param bucket     Bucket 名稱
     * @param objectName 物件 Key
     * @return 非同步執行結果的 {@link CompletableFuture}
     */
    @Async(AsyncExecutorConfig.S3_ASYNC_EXECUTOR)
    public CompletableFuture<Void> deleteFileAsynchronously(String bucket, String objectName) {
        try {
            DeleteObjectRequest request = DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectName)
                    .build();
            s3Client.deleteObject(request);
            log.debug("非同步刪除完成: {}/{}", bucket, objectName);
            return CompletableFuture.completedFuture(null);
        } catch (Exception e) {
            log.error("非同步刪除失敗: {}/{}", bucket, objectName, e);
            return CompletableFuture.failedFuture(
                    new FileStorageException("非同步刪除檔案失敗: " + objectName, e));
        }
    }
}
