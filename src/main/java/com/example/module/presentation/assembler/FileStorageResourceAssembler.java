package com.example.module.presentation.assembler;

import com.example.module.application.command.BindFileCommand;
import com.example.module.application.command.CloneFileCommand;
import com.example.module.application.command.CompleteMultipartUploadCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.command.InitiateMultipartUploadCommand;
import com.example.module.application.command.StoreFileCommand;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.exception.FileStorageException;
import com.example.module.presentation.resource.in.BindFileResource;
import com.example.module.presentation.resource.in.CloneFileResource;
import com.example.module.presentation.resource.in.CompleteMultipartUploadResource;
import com.example.module.presentation.resource.in.GeneratePresignedUploadResource;
import com.example.module.presentation.resource.in.GenerateStagingPresignedUploadResource;
import com.example.module.presentation.resource.in.InitiateMultipartUploadResource;
import com.example.module.presentation.resource.out.FileBoundResource;
import com.example.module.presentation.resource.out.FileClonedResource;
import com.example.module.presentation.resource.out.FileListedResource;
import com.example.module.presentation.resource.out.FileRetrievedResource;
import com.example.module.presentation.resource.out.FileUploadedResource;
import com.example.module.presentation.resource.out.MultipartUploadCompletedResource;
import com.example.module.presentation.resource.out.MultipartUploadInitiatedResource;
import com.example.module.presentation.resource.out.PresignedUrlGeneratedResource;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 檔案儲存表現層防腐轉換器 (Presentation Layer - Assembler)。
 * <p>
 * 專門負責將 HTTP 請求載體（{@code resource/in/} 與 {@link MultipartFile}）轉換為純應用層 Command，
 * 以及將應用層 DTO Result 轉換為對外回應載體（{@code resource/out/}），確保 Resource 維持純資料載體職責。
 */
@Component
public class FileStorageResourceAssembler {

    private static final int DEFAULT_EXPIRY_MINUTES = 15;

    /**
     * 將 Spring Web {@link MultipartFile} 與表單參數轉換為純 Java {@link StoreFileCommand}。
     *
     * @param tenantId 租戶識別碼
     * @param bucket   目標 Bucket 名稱
     * @param file     HTTP 上傳檔案
     * @return 純 Java 儲存檔案命令
     */
    public StoreFileCommand toStoreCommand(String tenantId, String bucket, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileStorageException("上傳檔案不可為空");
        }
        try {
            String originalFileName = (file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank())
                    ? file.getOriginalFilename()
                    : "unnamed";
            return new StoreFileCommand(
                    tenantId,
                    bucket,
                    originalFileName,
                    file.getContentType(),
                    file.getSize(),
                    file.getInputStream());
        } catch (IOException e) {
            throw new FileStorageException("讀取上傳檔案串流失敗: " + e.getMessage(), e);
        }
    }

    /**
     * 將 Spring Web {@link MultipartFile} 與租戶參數轉換為單桶微服務專用之純 Java {@link StoreFileCommand}
     * （Bucket 固定留空，由 Application Service 強制綁定 {@code s3.default-bucket}）。
     *
     * @param tenantId 租戶識別碼（選填，未填由應用層預設為 {@code default}）
     * @param file     HTTP 上傳檔案
     * @return 純 Java 儲存檔案命令
     */
    public StoreFileCommand toDefaultStoreCommand(String tenantId, MultipartFile file) {
        return toStoreCommand(tenantId, null, file);
    }

    /**
     * 將預簽名上傳請求載體轉換為應用層命令。
     *
     * @param resource 請求載體
     * @return 簽發預簽名上傳命令
     */
    public GeneratePresignedUploadCommand toGeneratePresignedUploadCommand(GeneratePresignedUploadResource resource) {
        int expiry = resource.expiryMinutes() != null ? resource.expiryMinutes() : DEFAULT_EXPIRY_MINUTES;
        return new GeneratePresignedUploadCommand(
                resource.tenantId(),
                resource.bucket(),
                resource.originalFileName(),
                resource.contentType(),
                expiry);
    }

    /**
     * 將兩段式上傳暫存區預簽名請求載體轉換為應用層命令（bucket 設為 null 由應用層統一導向暫存桶）。
     *
     * @param resource 暫存區預簽名請求載體
     * @return 簽發預簽名上傳命令
     */
    public GeneratePresignedUploadCommand toGenerateStagingPresignedUploadCommand(
            GenerateStagingPresignedUploadResource resource) {
        int expiry = resource.expiryMinutes() != null ? resource.expiryMinutes() : DEFAULT_EXPIRY_MINUTES;
        return new GeneratePresignedUploadCommand(
                resource.tenantId(),
                null,
                resource.originalFileName(),
                resource.contentType(),
                expiry);
    }

    /**
     * 將兩段式上傳綁定請求載體與檔案識別碼轉換為應用層綁定命令。
     *
     * @param fileId   檔案唯一識別碼
     * @param resource 綁定請求載體（可為 null，代表使用預設正式區 Bucket）
     * @return 檔案綁定命令
     */
    public BindFileCommand toBindCommand(String fileId, BindFileResource resource) {
        if (resource == null) {
            return new BindFileCommand(fileId, null, null, null);
        }
        return new BindFileCommand(
                fileId,
                resource.tenantId(),
                resource.targetBucket(),
                resource.contentLength());
    }

    /**
     * 將複製請求載體與來源檔案識別碼轉換為應用層命令。
     *
     * @param sourceFileId 來源檔案識別碼
     * @param resource     請求載體（可為 null，代表全數沿用來源設定）
     * @return 複製檔案命令
     */
    public CloneFileCommand toCloneCommand(String sourceFileId, CloneFileResource resource) {
        if (resource == null) {
            return new CloneFileCommand(sourceFileId, null, null, null);
        }
        return new CloneFileCommand(
                sourceFileId,
                resource.targetTenantId(),
                resource.targetBucket(),
                resource.targetFileName());
    }

    /**
     * 將初始化分段上傳請求載體轉換為應用層命令。
     *
     * @param resource 請求載體
     * @return 初始化分段上傳命令
     */
    public InitiateMultipartUploadCommand toInitiateMultipartCommand(InitiateMultipartUploadResource resource) {
        return new InitiateMultipartUploadCommand(
                resource.tenantId(),
                resource.bucket(),
                resource.originalFileName(),
                resource.contentType());
    }

    /**
     * 將完成分段上傳請求載體轉換為應用層命令。
     *
     * @param uploadId 分段上傳識別碼
     * @param resource 請求載體
     * @return 完成分段上傳命令
     */
    public CompleteMultipartUploadCommand toCompleteMultipartCommand(
            String uploadId,
            CompleteMultipartUploadResource resource) {
        return new CompleteMultipartUploadCommand(uploadId, resource.partETags(), resource.contentLength());
    }

    /**
     * 將應用層檔案結果轉換為上傳完成回應載體。
     *
     * @param result 檔案結果 DTO
     * @return 上傳完成回應載體
     */
    public FileUploadedResource toUploadedResource(FileGottenResult result) {
        return new FileUploadedResource(
                result.fileId(),
                result.tenantId(),
                result.bucket(),
                result.objectKey(),
                result.originalFileName(),
                result.contentType(),
                result.contentLength(),
                result.status(),
                result.createdAt());
    }

    /**
     * 將應用層檔案結果轉換為兩段式綁定完成回應載體。
     *
     * @param result 檔案結果 DTO
     * @return 綁定完成回應載體
     */
    public FileBoundResource toBoundResource(FileGottenResult result) {
        return new FileBoundResource(
                result.fileId(),
                result.tenantId(),
                result.bucket(),
                result.objectKey(),
                result.originalFileName(),
                result.contentType(),
                result.contentLength(),
                result.status(),
                result.createdAt(),
                result.updatedAt());
    }

    /**
     * 將應用層檔案結果轉換為查詢回應載體。
     *
     * @param result 檔案結果 DTO
     * @return 查詢回應載體
     */
    public FileRetrievedResource toRetrievedResource(FileGottenResult result) {
        return new FileRetrievedResource(
                result.fileId(),
                result.tenantId(),
                result.bucket(),
                result.objectKey(),
                result.originalFileName(),
                result.contentType(),
                result.contentLength(),
                result.status(),
                result.createdAt(),
                result.updatedAt());
    }

    /**
     * 將應用層檔案結果轉換為複製完成回應載體。
     *
     * @param result 新檔案結果 DTO
     * @return 複製完成回應載體
     */
    public FileClonedResource toClonedResource(FileGottenResult result) {
        return new FileClonedResource(
                result.fileId(),
                result.tenantId(),
                result.bucket(),
                result.objectKey(),
                result.originalFileName(),
                result.contentType(),
                result.contentLength(),
                result.status(),
                result.createdAt());
    }

    /**
     * 將分頁查詢結果 DTO 轉換為分頁清單回應載體。
     *
     * @param result 分頁查詢結果 DTO
     * @return 分頁清單回應載體
     */
    public FileListedResource toListedResource(FileListSearchedResult result) {
        return new FileListedResource(result.fileKeys(), result.lastKey(), result.hasMore());
    }

    /**
     * 將預簽名結果 DTO 轉換為預簽名回應載體。
     *
     * @param result 預簽名結果 DTO
     * @return 預簽名回應載體
     */
    public PresignedUrlGeneratedResource toPresignedUrlResource(PresignedUrlGottenResult result) {
        return new PresignedUrlGeneratedResource(
                result.fileId(),
                result.bucket(),
                result.objectKey(),
                result.url(),
                result.expiryMinutes());
    }

    /**
     * 將分段上傳工作階段結果轉換為初始化完成回應載體。
     *
     * @param result 分段工作階段 DTO
     * @return 初始化完成回應載體
     */
    public MultipartUploadInitiatedResource toMultipartInitiatedResource(MultipartUploadGottenResult result) {
        return new MultipartUploadInitiatedResource(
                result.uploadId(),
                result.fileId(),
                result.bucket(),
                result.objectKey(),
                result.originalFileName(),
                result.status(),
                result.createdAt());
    }

    /**
     * 將分段上傳工作階段結果轉換為合併完成回應載體。
     *
     * @param result 分段工作階段 DTO
     * @return 合併完成回應載體
     */
    public MultipartUploadCompletedResource toMultipartCompletedResource(MultipartUploadGottenResult result) {
        return new MultipartUploadCompletedResource(
                result.uploadId(),
                result.fileId(),
                result.bucket(),
                result.objectKey(),
                result.status(),
                result.updatedAt());
    }
}
