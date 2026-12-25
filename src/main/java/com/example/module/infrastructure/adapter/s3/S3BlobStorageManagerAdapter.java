package com.example.module.infrastructure.adapter.s3;

import com.example.module.application.command.CloneFilePairCommand;
import com.example.module.application.command.UploadFileContentCommand;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.exception.FileStorageException;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.infrastructure.helper.S3AsyncFileHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedUploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * 通用 S3 協議物件儲存管理適配器 (Infrastructure Layer - Outbound Adapter)。
 * <p>
 * 實作 {@link BlobStorageManagerPort}，完全基於 AWS SDK for Java v2（{@link S3Client} 與
 * {@link S3Presigner}）
 * 支援多數標準 S3 協議實作（AWS S3、MinIO、RustFS、Cloudflare R2、Ceph RGW 等）。
 * <p>
 * 依據六角形架構規範宣告為 package-private，隱藏底層 SDK 實作細節，對外僅透過
 * {@link BlobStorageManagerPort} 暴露能力。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class S3BlobStorageManagerAdapter implements BlobStorageManagerPort {

    private static final int S3_MAX_BATCH_DELETE_SIZE = 1000;
    private static final int HTTP_STATUS_NOT_FOUND = 404;

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final S3AsyncFileHelper asyncFileHelper;

    @Override
    public boolean checkBucketExists(String bucket) {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            return true;
        } catch (NoSuchBucketException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == HTTP_STATUS_NOT_FOUND) {
                return false;
            }
            log.error("發生錯誤，Bucket 不存在:{}", bucket, e);
            throw new FileStorageException("檢查 Bucket 是否存在時發生錯誤: " + bucket, e);
        } catch (Exception e) {
            throw new FileStorageException("檢查 Bucket 是否存在時發生非預期錯誤: " + bucket, e);
        }
    }

    @Override
    public void createBucketIfNotExists(String bucket) {
        if (checkBucketExists(bucket)) {
            return;
        }
        try {
            log.debug("Bucket [{}] 不存在，自動建立中...", bucket);
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        } catch (BucketAlreadyOwnedByYouException e) {
            log.debug("Bucket [{}] 已於併發請求中建立完成", bucket);
        } catch (Exception e) {
            throw new FileStorageException("建立 Bucket 失敗: " + bucket, e);
        }
    }

    @Override
    public boolean doesObjectExist(String bucket, String objectKey) {
        try {
            s3Client.headObject(HeadObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == HTTP_STATUS_NOT_FOUND) {
                return false;
            }
            throw new FileStorageException(
                String.format("檢查物件存在性失敗（HTTP %d）: %s/%s", e.statusCode(), bucket, objectKey), e);
        } catch (Exception e) {
            throw new FileStorageException(
                String.format("檢查物件存在性發生非預期錯誤: %s/%s", bucket, objectKey), e);
        }
    }

    @Override
    public String uploadFile(String bucket, UploadFileContentCommand command) {
        validateUploadCommand(command);
        return uploadFile(bucket, command, null, command.originalFileName());
    }

    @Override
    public String uploadFile(String bucket, UploadFileContentCommand command, String filePath, String fileName) {
        validateUploadCommand(command);
        if (!isNotBlank(fileName)) {
            throw new FileStorageException("上傳檔名不可為空");
        }
        if (!checkBucketExists(bucket)) {
            throw new FileStorageException("目標 Bucket 不存在，請先於物件儲存服務手動建立: " + bucket);
        }

        String objectKey = buildObjectKey(filePath, fileName);
        String contentType = resolvePreviewContentType(
            isNotBlank(command.originalFileName()) ? command.originalFileName() : fileName,
            command.contentType());

        try {
            PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .contentType(contentType)
                .contentLength(command.contentLength())
                .build();
            s3Client.putObject(request, RequestBody.fromInputStream(command.content(), command.contentLength()));
            log.debug("檔案上傳成功: {}/{} (Content-Type={})", bucket, objectKey, contentType);
            return objectKey;
        } catch (Exception e) {
            throw new FileStorageException(String.format("上傳檔案失敗: %s/%s", bucket, objectKey), e);
        }
    }

    @Override
    public InputStream downloadFile(String bucket, String filePath, String fileName) {
        return downloadFile(bucket, buildObjectKey(filePath, fileName));
    }

    @Override
    public InputStream downloadFile(String bucket, String objectKey) {
        try {
            GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build();
            return s3Client.getObject(request);
        } catch (Exception e) {
            throw new FileStorageException(String.format("下載檔案失敗: %s/%s", bucket, objectKey), e);
        }
    }

    @Override
    public void deleteFile(String bucket, String filePath, String fileName) {
        deleteFile(bucket, buildObjectKey(filePath, fileName));
    }

    @Override
    public void deleteFile(String bucket, String objectKey) {
        try {
            DeleteObjectRequest request = DeleteObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build();
            s3Client.deleteObject(request);
            log.debug("檔案刪除成功: {}/{}", bucket, objectKey);
        } catch (Exception e) {
            throw new FileStorageException(String.format("刪除檔案失敗: %s/%s", bucket, objectKey), e);
        }
    }

    @Override
    public List<String> listFiles(String bucket, String prefix) {
        List<String> fileKeys = new ArrayList<>();
        try {
            ListObjectsV2Request.Builder requestBuilder = ListObjectsV2Request.builder().bucket(bucket);
            if (isNotBlank(prefix)) {
                requestBuilder.prefix(prefix);
            }
            ListObjectsV2Iterable responses = s3Client.listObjectsV2Paginator(requestBuilder.build());
            for (ListObjectsV2Response page : responses) {
                for (S3Object object : page.contents()) {
                    if (!isDirectoryMarker(object)) {
                        fileKeys.add(object.key());
                    }
                }
            }
            return fileKeys;
        } catch (Exception e) {
            throw new FileStorageException("取得檔案列表發生錯誤: " + e.getMessage(), e);
        }
    }

    @Override
    public FileListSearchedResult listPagedFiles(String bucket, String prefix, String startAfter, int maxKeys) {
        if (maxKeys <= 0) {
            throw new FileStorageException("分頁參數 maxKeys 必須大於 0");
        }
        try {
            ListObjectsV2Request.Builder builder = ListObjectsV2Request.builder()
                .bucket(bucket)
                .maxKeys(maxKeys);
            if (isNotBlank(prefix)) {
                builder.prefix(prefix);
            }
            if (isNotBlank(startAfter)) {
                builder.startAfter(startAfter);
            }

            ListObjectsV2Response response = s3Client.listObjectsV2(builder.build());
            List<String> fileKeys = new ArrayList<>();
            String lastKey = null;
            for (S3Object object : response.contents()) {
                if (!isDirectoryMarker(object)) {
                    String key = object.key();
                    fileKeys.add(key);
                    lastKey = key;
                }
            }
            boolean hasMore = Boolean.TRUE.equals(response.isTruncated());
            return new FileListSearchedResult(fileKeys, lastKey, hasMore);
        } catch (Exception e) {
            throw new FileStorageException("取得分頁檔案列表發生錯誤: " + e.getMessage(), e);
        }
    }

    @Override
    public void cloneFile(String bucket, String sourceObject, String targetObject) {
        cloneFile(bucket, sourceObject, bucket, targetObject);
    }

    @Override
    public void cloneFile(String sourceBucket, String sourceObject, String targetBucket, String targetObject) {
        try {
            CopyObjectRequest request = CopyObjectRequest.builder()
                .sourceBucket(sourceBucket)
                .sourceKey(sourceObject)
                .destinationBucket(targetBucket)
                .destinationKey(targetObject)
                .build();
            s3Client.copyObject(request);
            log.debug("檔案複製成功: {}/{} -> {}/{}", sourceBucket, sourceObject, targetBucket, targetObject);
        } catch (Exception e) {
            throw new FileStorageException("檔案複製發生錯誤: " + e.getMessage(), e);
        }
    }

    @Override
    public void cloneFiles(String bucket, List<CloneFilePairCommand> pairs) {
        if (pairs == null || pairs.isEmpty()) {
            return;
        }
        List<CompletableFuture<Void>> futures = pairs.stream()
            .map(pair -> asyncFileHelper.cloneFileAsynchronously(bucket, pair.sourceKey(), pair.targetKey()))
            .toList();
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            log.info("批次複製檔案完成，共 {} 筆", pairs.size());
        } catch (CompletionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof FileStorageException fileStorageException) {
                throw fileStorageException;
            }
            throw new FileStorageException("批次複製檔案發生錯誤: " + cause.getMessage(), cause);
        }
    }

    @Override
    public void deleteFilesByPrefix(String bucket, String prefix) {
        if (!isNotBlank(prefix)) {
            throw new FileStorageException("無法刪除無前綴之所有檔案");
        }
        try {
            ListObjectsV2Request listRequest = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix(prefix)
                .build();
            ListObjectsV2Iterable pages = s3Client.listObjectsV2Paginator(listRequest);

            int totalDeleted = 0;
            List<ObjectIdentifier> batch = new ArrayList<>(S3_MAX_BATCH_DELETE_SIZE);
            for (ListObjectsV2Response page : pages) {
                for (S3Object object : page.contents()) {
                    batch.add(ObjectIdentifier.builder().key(object.key()).build());
                    if (batch.size() == S3_MAX_BATCH_DELETE_SIZE) {
                        executeBatchDelete(bucket, batch);
                        totalDeleted += batch.size();
                        batch.clear();
                    }
                }
            }
            if (!batch.isEmpty()) {
                executeBatchDelete(bucket, batch);
                totalDeleted += batch.size();
            }
            log.info("以前綴 [{}] 批次刪除檔案完成，共 {} 筆", prefix, totalDeleted);
        } catch (FileStorageException e) {
            throw e;
        } catch (Exception e) {
            log.error("以前綴 [{}] 刪除檔案失敗", prefix, e);
            throw new FileStorageException("以前綴刪除檔案失敗: " + e.getMessage(), e);
        }
    }

    // ==========================================
    // Pre-signed URL 支援
    // ==========================================

    @Override
    public String getPresignedUploadUrl(String bucket, String objectName, int expiryMinutes) {
        validateExpiryMinutes(expiryMinutes);
        try {
            PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .build();
            PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(expiryMinutes))
                .putObjectRequest(putObjectRequest)
                .build();
            PresignedPutObjectRequest presigned = s3Presigner.presignPutObject(presignRequest);
            return presigned.url().toString();
        } catch (Exception e) {
            throw new FileStorageException(String.format("產生預簽名上傳連結失敗: %s/%s", bucket, objectName), e);
        }
    }

    @Override
    public String getPresignedDownloadUrl(
        String bucket,
        String objectName,
        String originalFileName,
        String mimeType,
        boolean isDownload,
        int expiryMinutes) {
        validateExpiryMinutes(expiryMinutes);
        try {
            String dispositionType = isDownload ? "attachment" : "inline";
            String contentDisposition = buildContentDisposition(dispositionType, originalFileName);

            GetObjectRequest.Builder getObjectRequestBuilder = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .responseContentDisposition(contentDisposition);

            if (!isDownload) {
                String previewContentType = resolvePreviewContentType(originalFileName, mimeType);
                getObjectRequestBuilder.responseContentType(previewContentType);
            }

            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(expiryMinutes))
                .getObjectRequest(getObjectRequestBuilder.build())
                .build();

            PresignedGetObjectRequest presigned = s3Presigner.presignGetObject(presignRequest);
            return presigned.url().toString();
        } catch (Exception e) {
            throw new FileStorageException(String.format("產生預簽名下載連結失敗: %s/%s", bucket, objectName), e);
        }
    }

    // ==========================================
    // 分段上傳 (Multipart Upload) 支援
    // ==========================================

    @Override
    public String initiateMultipartUpload(String bucket, String objectName, String contentType) {
        try {
            String resolvedContentType = resolvePreviewContentType(objectName, contentType);
            CreateMultipartUploadRequest request = CreateMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .contentType(resolvedContentType)
                .build();
            CreateMultipartUploadResponse response = s3Client.createMultipartUpload(request);
            return response.uploadId();
        } catch (Exception e) {
            throw new FileStorageException(String.format("初始化分段上傳失敗: %s/%s", bucket, objectName), e);
        }
    }

    @Override
    public String getPresignedUploadPartUrl(
        String bucket,
        String objectName,
        String uploadId,
        int partNumber,
        int expiryMinutes) {
        validateExpiryMinutes(expiryMinutes);
        if (partNumber < 1 || partNumber > 10000) {
            throw new FileStorageException("分段序號 partNumber 必須介於 1 與 10000 之間");
        }
        try {
            UploadPartRequest uploadPartRequest = UploadPartRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .uploadId(uploadId)
                .partNumber(partNumber)
                .build();

            UploadPartPresignRequest presignRequest = UploadPartPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(expiryMinutes))
                .uploadPartRequest(uploadPartRequest)
                .build();

            PresignedUploadPartRequest presignedRequest = s3Presigner.presignUploadPart(presignRequest);
            return presignedRequest.url().toString();
        } catch (Exception e) {
            throw new FileStorageException(
                String.format("產生分段上傳預簽名連結失敗: %s/%s (part=%d)", bucket, objectName, partNumber), e);
        }
    }

    @Override
    public void completeMultipartUpload(String bucket, String objectName, String uploadId,
                                        Map<Integer, String> partETags) {
        if (partETags == null || partETags.isEmpty()) {
            throw new FileStorageException("完成分段上傳時 partETags 不可為空");
        }
        try {
            List<CompletedPart> completedParts = partETags.entrySet().stream()
                .map(entry -> CompletedPart.builder()
                    .partNumber(entry.getKey())
                    .eTag(normalizeETag(entry.getValue()))
                    .build())
                .sorted(Comparator.comparing(CompletedPart::partNumber))
                .toList();

            CompletedMultipartUpload completedMultipartUpload = CompletedMultipartUpload.builder()
                .parts(completedParts)
                .build();

            CompleteMultipartUploadRequest request = CompleteMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .uploadId(uploadId)
                .multipartUpload(completedMultipartUpload)
                .build();

            s3Client.completeMultipartUpload(request);
            log.debug("分段上傳合併完成: {}/{} (parts={})", bucket, objectName, completedParts.size());
        } catch (Exception e) {
            throw new FileStorageException(String.format("合併分段上傳失敗: %s/%s", bucket, objectName), e);
        }
    }

    @Override
    public void abortMultipartUpload(String bucket, String objectName, String uploadId) {
        try {
            AbortMultipartUploadRequest request = AbortMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(objectName)
                .uploadId(uploadId)
                .build();
            s3Client.abortMultipartUpload(request);
            log.debug("分段上傳已中止: {}/{} (uploadId={})", bucket, objectName, uploadId);
        } catch (Exception e) {
            throw new FileStorageException(String.format("中止分段上傳失敗: %s/%s", bucket, objectName), e);
        }
    }

    // ==========================================
    // 內部輔助方法
    // ==========================================

    private void executeBatchDelete(String bucket, List<ObjectIdentifier> identifiers) {
        DeleteObjectsRequest deleteRequest = DeleteObjectsRequest.builder()
            .bucket(bucket)
            .delete(Delete.builder().objects(List.copyOf(identifiers)).quiet(false).build())
            .build();
        DeleteObjectsResponse response = s3Client.deleteObjects(deleteRequest);
        if (response.hasErrors() && !response.errors().isEmpty()) {
            String errorSummary = response.errors().stream()
                .map(err -> err.key() + "(" + err.code() + ": " + err.message() + ")")
                .reduce((a, b) -> a + ", " + b)
                .orElse("unknown");
            throw new FileStorageException("批次刪除部分物件失敗: " + errorSummary);
        }
    }

    private String buildObjectKey(String filePath, String fileName) {
        if (!isNotBlank(filePath)) {
            return fileName;
        }
        String normalizedPath = filePath.endsWith("/") ? filePath : filePath + "/";
        return normalizedPath + fileName;
    }

    private String buildContentDisposition(String dispositionType, String originalFileName) {
        if (isNotBlank(originalFileName)) {
            String encodedFilename = URLEncoder.encode(originalFileName, StandardCharsets.UTF_8).replace("+", "%20");
            return dispositionType + "; filename*=UTF-8''" + encodedFilename;
        }
        return dispositionType;
    }

    /**
     * 推導預覽專用的 Content-Type，針對文字、Markdown 與程式碼檔案強制附加 {@code charset=utf-8}，
     * 避免瀏覽器在 Windows 繁體中文環境下退回 Big5 / MS950 解析導致亂碼。
     */
    private String resolvePreviewContentType(String fileName, String rawMimeType) {
        String ext = "";
        if (isNotBlank(fileName) && fileName.contains(".")) {
            ext = fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase();
        }

        return switch (ext) {
            case "md", "markdown" -> "text/markdown; charset=utf-8";
            case "txt", "log" -> "text/plain; charset=utf-8";
            case "json" -> "application/json; charset=utf-8";
            case "csv" -> "text/csv; charset=utf-8";
            case "html", "htm" -> "text/html; charset=utf-8";
            case "xml" -> "application/xml; charset=utf-8";
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "svg" -> "image/svg+xml; charset=utf-8";
            case "webp" -> "image/webp";
            default -> {
                if (isNotBlank(rawMimeType) && !"application/octet-stream".equalsIgnoreCase(rawMimeType)) {
                    if (rawMimeType.startsWith("text/") && !rawMimeType.toLowerCase().contains("charset")) {
                        yield rawMimeType + "; charset=utf-8";
                    }
                    yield rawMimeType;
                }
                yield "application/octet-stream";
            }
        };
    }

    private String normalizeETag(String rawETag) {
        if (!isNotBlank(rawETag)) {
            throw new FileStorageException("分段 ETag 不可為空");
        }
        return rawETag.trim();
    }

    private boolean isDirectoryMarker(S3Object object) {
        return object.key() != null && object.key().endsWith("/") && Long.valueOf(0L).equals(object.size());
    }

    private void validateUploadCommand(UploadFileContentCommand command) {
        if (command == null || command.content() == null) {
            throw new FileStorageException("上傳命令與檔案串流不可為 null");
        }
        if (command.contentLength() < 0) {
            throw new FileStorageException("檔案大小 contentLength 不可小於 0");
        }
    }

    private void validateExpiryMinutes(int expiryMinutes) {
        if (expiryMinutes <= 0) {
            throw new FileStorageException("預簽名有效分鐘數 expiryMinutes 必須大於 0");
        }
    }

    private boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
