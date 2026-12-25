package com.example.module.application.service;

import com.example.module.application.dto.FileContentGottenResult;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.port.in.GetFileUseCase;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.query.GetFileQuery;
import com.example.module.application.query.ListFilesQuery;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 檔案儲存查詢服務 (Application Layer - CQRS QueryService)。
 * <p>
 * 實作唯讀性質的 {@link GetFileUseCase}，負責查詢中繼資料、取得下載資料流與分頁列舉 S3 檔案。
 */
@Service
@Transactional(readOnly = true)
public class FileStorageQueryService implements GetFileUseCase {

    private final BlobStorageManagerPort blobStorageManagerPort;
    private final FileMetadataRepositoryPort fileMetadataRepositoryPort;
    private final String defaultBucket;

    /**
     * 建構檔案儲存查詢服務。
     *
     * @param blobStorageManagerPort     底層 S3 儲存 Outbound Port
     * @param fileMetadataRepositoryPort 檔案中繼資料儲存庫 Outbound Port
     * @param defaultBucket              於 Application Service 注入之預設 Bucket（對應 {@code s3.default-bucket}，須先手動建立）
     */
    public FileStorageQueryService(
            BlobStorageManagerPort blobStorageManagerPort,
            FileMetadataRepositoryPort fileMetadataRepositoryPort,
            @Value("${s3.default-bucket:s3-test-bucket}") String defaultBucket) {
        this.blobStorageManagerPort = blobStorageManagerPort;
        this.fileMetadataRepositoryPort = fileMetadataRepositoryPort;
        this.defaultBucket = defaultBucket;
    }

    @Override
    public FileGottenResult getFileMetadata(GetFileQuery query) {
        return findMetadataOrThrow(query.fileId());
    }

    @Override
    public FileContentGottenResult downloadFile(GetFileQuery query) {
        FileGottenResult metadata = findMetadataOrThrow(query.fileId());
        InputStream content = blobStorageManagerPort.downloadFile(metadata.bucket(), metadata.objectKey());
        return new FileContentGottenResult(metadata, content);
    }

    @Override
    public FileListSearchedResult listFiles(ListFilesQuery query) {
        String bucket = (query.bucket() != null && !query.bucket().isBlank())
                ? query.bucket().trim()
                : defaultBucket;
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("目標 Bucket 名稱不可為空，請明確指定已建立之 Bucket");
        }
        return blobStorageManagerPort.listPagedFiles(
                bucket.trim(), query.prefix(), query.startAfter(), query.maxKeys());
    }

    private FileGottenResult findMetadataOrThrow(String fileId) {
        return fileMetadataRepositoryPort.findByFileId(fileId)
                .orElseThrow(() -> new FileNotFoundException("找不到指定的檔案中繼資料: " + fileId));
    }
}
