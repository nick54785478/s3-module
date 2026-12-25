package com.example.module.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.module.application.dto.FileContentGottenResult;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.port.out.BlobStorageManagerPort;
import com.example.module.application.port.out.FileMetadataRepositoryPort;
import com.example.module.application.query.GetFileQuery;
import com.example.module.application.query.ListFilesQuery;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link FileStorageQueryService} UseCase 單元測試。
 */
@ExtendWith(MockitoExtension.class)
class FileStorageQueryServiceTest {

    @Mock
    private BlobStorageManagerPort blobStorageManagerPort;

    @Mock
    private FileMetadataRepositoryPort fileMetadataRepositoryPort;

    private FileStorageQueryService queryService;

    @BeforeEach
    void setUp() {
        queryService = new FileStorageQueryService(
                blobStorageManagerPort,
                fileMetadataRepositoryPort,
                "s3-test-bucket");
    }

    /**
     * Feature: 查詢檔案中繼資料 UseCase
     * Scenario: 查詢存在與不存在的檔案識別碼
     *   Given 資料庫存在 file-1 且不存在 missing-file
     *   When 呼叫 getFileMetadata()
     *   Then 存在時應回傳完整中繼資料，不存在時應拋出 FileNotFoundException
     */
    @Test
    void getFileMetadataReturnsResultOrThrowsNotFound() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult metadata = new FileGottenResult(
                "file-1", "t1", "bucket-a", "k1", "a.pdf", "application/pdf", 1024L, "ACTIVE", now, now);
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(metadata));
        when(fileMetadataRepositoryPort.findByFileId("missing-file")).thenReturn(Optional.empty());

        assertThat(queryService.getFileMetadata(new GetFileQuery("file-1"))).isEqualTo(metadata);
        assertThatThrownBy(() -> queryService.getFileMetadata(new GetFileQuery("missing-file")))
                .isInstanceOf(FileNotFoundException.class);
    }

    /**
     * Feature: 下載檔案內容串流 UseCase
     * Scenario: 依檔案識別碼同時取得中繼資料與 S3 內容串流
     *   Given 資料庫存在 file-1 且底層 S3 可下載對應串流
     *   When 呼叫 downloadFile()
     *   Then 應回傳包含中繼資料與對應 InputStream 的 FileContentGottenResult
     */
    @Test
    void downloadFileReturnsMetadataAndStream() {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult metadata = new FileGottenResult(
                "file-1", "t1", "bucket-a", "k1", "hello.txt", "text/plain", 5L, "ACTIVE", now, now);
        InputStream stream = new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8));
        when(fileMetadataRepositoryPort.findByFileId("file-1")).thenReturn(Optional.of(metadata));
        when(blobStorageManagerPort.downloadFile("bucket-a", "k1")).thenReturn(stream);

        FileContentGottenResult result = queryService.downloadFile(new GetFileQuery("file-1"));

        assertThat(result.metadata()).isEqualTo(metadata);
        assertThat(result.content()).isSameAs(stream);
    }

    /**
     * Feature: 分頁列舉檔案 UseCase
     * Scenario: 查詢未指定 Bucket 時自動採用 yml 設定之 s3-test-bucket
     *   Given ListFilesQuery 未指定 bucket 且 prefix 為 "docs/"
     *   When 呼叫 listFiles()
     *   Then 應向 s3-test-bucket 查詢並原樣回傳分頁結果
     */
    @Test
    void listFilesUsesConfiguredBucketWhenBlank() {
        FileListSearchedResult expected = new FileListSearchedResult(List.of("docs/a.md"), "docs/a.md", false);
        when(blobStorageManagerPort.listPagedFiles("s3-test-bucket", "docs/", null, 20)).thenReturn(expected);

        FileListSearchedResult actual = queryService.listFiles(new ListFilesQuery(" ", "docs/", null, 20));

        assertThat(actual).isEqualTo(expected);
        verify(blobStorageManagerPort).listPagedFiles("s3-test-bucket", "docs/", null, 20);
    }
}
