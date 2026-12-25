package com.example.module.infrastructure.adapter.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.example.module.application.command.CloneFilePairCommand;
import com.example.module.application.command.UploadFileContentCommand;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.exception.FileStorageException;
import com.example.module.infrastructure.adapter.s3.S3BlobStorageManagerAdapter;
import com.example.module.infrastructure.helper.S3AsyncFileHelper;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * {@link S3BlobStorageManagerAdapter} 單元測試。
 * <p>
 * 驗證純 AWS SDK v2 實作之 Bucket 管理、單檔存取、分頁查詢、批次複製／前綴刪除、
 * 預簽名連結（含 UTF-8 編碼與預覽 Content-Type）及大檔案分段上傳完整行為。
 */
@ExtendWith(MockitoExtension.class)
class S3BlobStorageManagerAdapterTest {

        @Mock
        private S3Client s3Client;

        @Mock
        private S3AsyncFileHelper asyncFileHelper;

        private S3Presigner s3Presigner;
        private S3BlobStorageManagerAdapter adapter;

        @BeforeEach
        void setUp() {
                s3Presigner = S3Presigner.builder()
                                .endpointOverride(URI.create("http://localhost:9000"))
                                .region(Region.US_EAST_1)
                                .credentialsProvider(StaticCredentialsProvider.create(
                                                AwsBasicCredentials.create("test-ak", "test-sk")))
                                .serviceConfiguration(S3Configuration.builder()
                                                .pathStyleAccessEnabled(true)
                                                .build())
                                .build();
                adapter = new S3BlobStorageManagerAdapter(s3Client, s3Presigner, asyncFileHelper);
        }

        @AfterEach
        void tearDown() {
                s3Presigner.close();
        }

        /**
         * Feature: Bucket 存在性檢查與自動建立
         * Scenario: Bucket 不存在時自動建立，已存在時略過建立
         * Given S3 回報目標 Bucket 不存在（NoSuchBucketException）
         * When 呼叫 createBucketIfNotExists()
         * Then 應呼叫 S3Client.createBucket() 建立該 Bucket
         */
        @Test
        void createBucketIfNotExistsCreatesBucketWhenMissing() {
                when(s3Client.headBucket(any(HeadBucketRequest.class)))
                                .thenThrow(NoSuchBucketException.builder().message("Not found").build());

                adapter.createBucketIfNotExists("my-bucket");

                ArgumentCaptor<CreateBucketRequest> captor = ArgumentCaptor.forClass(CreateBucketRequest.class);
                verify(s3Client).createBucket(captor.capture());
                assertThat(captor.getValue().bucket()).isEqualTo("my-bucket");
        }

        /**
         * Feature: 物件存在性檢查與錯誤分類
         * Scenario: 物件存在、不存在（404）與權限不足（403）的差異處理
         * Given S3 headObject 分別回傳成功、NoSuchKeyException 與 403 AccessDenied
         * When 呼叫 doesObjectExist()
         * Then 成功回傳 true、404 回傳 false，而 403 應明確拋出 FileStorageException 不得靜默吞掉
         */
        @Test
        void doesObjectExistDistinguishesNotFoundFromSystemErrors() {
                when(s3Client.headObject(any(HeadObjectRequest.class)))
                                .thenReturn(HeadObjectResponse.builder().build())
                                .thenThrow(NoSuchKeyException.builder().message("Missing").build())
                                .thenThrow(S3Exception.builder().statusCode(403).message("Access Denied").build());

                assertThat(adapter.doesObjectExist("b", "ok.txt")).isTrue();
                assertThat(adapter.doesObjectExist("b", "missing.txt")).isFalse();
                assertThatThrownBy(() -> adapter.doesObjectExist("b", "forbidden.txt"))
                                .isInstanceOf(FileStorageException.class)
                                .hasMessageContaining("403");
        }

        /**
         * Feature: 單檔上傳與預覽 Content-Type 自動推導
         * Scenario: 上傳 Markdown 檔案至指定子目錄
         * Given Bucket 已存在且上傳指令包含 Markdown 內容
         * When 呼叫 uploadFile(bucket, command, "docs/2026", "guide.md")
         * Then 應以 "text/markdown; charset=utf-8" 上傳至 "docs/2026/guide.md" 並回傳標準 Object
         * Key
         */
        @Test
        void uploadFileNormalizesPathAndResolvesUtf8ContentType() {
                when(s3Client.headBucket(any(HeadBucketRequest.class)))
                                .thenReturn(HeadBucketResponse.builder().build());

                byte[] payload = "# Hello S3".getBytes(StandardCharsets.UTF_8);
                UploadFileContentCommand command = new UploadFileContentCommand(
                                new ByteArrayInputStream(payload),
                                payload.length,
                                "guide.md",
                                "application/octet-stream");

                String storedKey = adapter.uploadFile("docs-bucket", command, "docs/2026", "guide.md");

                assertThat(storedKey).isEqualTo("docs/2026/guide.md");
                ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
                verify(s3Client).putObject(requestCaptor.capture(), any(RequestBody.class));
                assertThat(requestCaptor.getValue().bucket()).isEqualTo("docs-bucket");
                assertThat(requestCaptor.getValue().key()).isEqualTo("docs/2026/guide.md");
                assertThat(requestCaptor.getValue().contentType()).isEqualTo("text/markdown; charset=utf-8");
                verify(s3Client, never()).createBucket(any(CreateBucketRequest.class));
        }

        /**
         * Feature: 手動建立 Bucket 防呆檢核
         * Scenario: 上傳至尚未手動建立的 Bucket 時拒絕並提示使用者先行建立
         * Given S3 回報目標 Bucket 不存在（NoSuchBucketException）
         * When 呼叫 uploadFile()
         * Then 應拋出 FileStorageException 且不可自動呼叫 createBucket()
         */
        @Test
        void uploadFileRejectsWhenBucketDoesNotExist() {
                when(s3Client.headBucket(any(HeadBucketRequest.class)))
                                .thenThrow(NoSuchBucketException.builder().message("Missing").build());

                byte[] payload = "data".getBytes(StandardCharsets.UTF_8);
                UploadFileContentCommand command = new UploadFileContentCommand(
                                new ByteArrayInputStream(payload), payload.length, "a.txt", "text/plain");

                assertThatThrownBy(() -> adapter.uploadFile("missing-bucket", command, null, "a.txt"))
                                .isInstanceOf(FileStorageException.class)
                                .hasMessageContaining("手動建立");
                verify(s3Client, never()).createBucket(any(CreateBucketRequest.class));
        }

        /**
         * Feature: 檔案下載與刪除
         * Scenario: 依路徑與檔名下載串流並刪除指定物件
         * Given 儲存體內存在 "reports/q4.pdf"
         * When 依序呼叫 downloadFile() 與 deleteFile()
         * Then 應回傳對應的檔案資料流並正確發送刪除請求
         */
        @Test
        void downloadAndDeleteFileUseNormalizedObjectKey() {
                ResponseInputStream<GetObjectResponse> responseStream = new ResponseInputStream<>(
                                GetObjectResponse.builder().build(),
                                new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));
                when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseStream);

                InputStream stream = adapter.downloadFile("bucket-a", "reports", "q4.pdf");
                adapter.deleteFile("bucket-a", "reports/", "q4.pdf");

                assertThat(stream).isSameAs(responseStream);
                ArgumentCaptor<GetObjectRequest> getCaptor = ArgumentCaptor.forClass(GetObjectRequest.class);
                verify(s3Client).getObject(getCaptor.capture());
                assertThat(getCaptor.getValue().key()).isEqualTo("reports/q4.pdf");

                ArgumentCaptor<DeleteObjectRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
                verify(s3Client).deleteObject(deleteCaptor.capture());
                assertThat(deleteCaptor.getValue().key()).isEqualTo("reports/q4.pdf");
        }

        /**
         * Feature: 分頁列舉物件
         * Scenario: 使用 ListObjectsV2 分頁查詢並過濾零位元組目錄標記
         * Given S3 回傳包含 1 個目錄標記、2 個檔案且 isTruncated 為 true 的分頁回應
         * When 呼叫 listPagedFiles("bucket-a", "docs/", "docs/a.txt", 2)
         * Then 應只回傳實際檔案鍵值、lastKey 為最後一筆檔案且 hasMore 為 true
         */
        @Test
        void listPagedFilesUsesIsTruncatedAndFiltersDirectoryMarkers() {
                ListObjectsV2Response response = ListObjectsV2Response.builder()
                                .contents(
                                                S3Object.builder().key("docs/").size(0L).build(),
                                                S3Object.builder().key("docs/b.txt").size(12L).build(),
                                                S3Object.builder().key("docs/c.txt").size(24L).build())
                                .isTruncated(true)
                                .build();
                when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(response);

                FileListSearchedResult result = adapter.listPagedFiles("bucket-a", "docs/", "docs/a.txt", 2);

                assertThat(result.fileKeys()).containsExactly("docs/b.txt", "docs/c.txt");
                assertThat(result.lastKey()).isEqualTo("docs/c.txt");
                assertThat(result.hasMore()).isTrue();
        }

        /**
         * Feature: 單檔與批次非同步複製
         * Scenario: 跨 Bucket 單檔複製與同 Bucket 批次非同步複製
         * Given 兩筆來源與目標對應的 CloneFilePairCommand
         * When 呼叫 cloneFile() 與 cloneFiles()
         * Then 應正確送出 CopyObjectRequest 並透過 S3AsyncFileHelper 非同步派發所有複製任務
         */
        @Test
        void cloneSingleAndBatchFilesSucceed() {
                when(asyncFileHelper.cloneFileAsynchronously("b1", "s1", "t1"))
                                .thenReturn(CompletableFuture.completedFuture(null));
                when(asyncFileHelper.cloneFileAsynchronously("b1", "s2", "t2"))
                                .thenReturn(CompletableFuture.completedFuture(null));

                adapter.cloneFile("src-bucket", "a.txt", "dst-bucket", "b.txt");
                adapter.cloneFiles("b1", List.of(
                                new CloneFilePairCommand("s1", "t1"),
                                new CloneFilePairCommand("s2", "t2")));

                ArgumentCaptor<CopyObjectRequest> copyCaptor = ArgumentCaptor.forClass(CopyObjectRequest.class);
                verify(s3Client).copyObject(copyCaptor.capture());
                assertThat(copyCaptor.getValue().sourceBucket()).isEqualTo("src-bucket");
                assertThat(copyCaptor.getValue().destinationBucket()).isEqualTo("dst-bucket");
                verify(asyncFileHelper).cloneFileAsynchronously("b1", "s1", "t1");
                verify(asyncFileHelper).cloneFileAsynchronously("b1", "s2", "t2");
        }

        /**
         * Feature: 依前綴批次刪除防呆與原生批次刪除
         * Scenario: 拒絕空白前綴並在有效前綴下使用 S3 原生 DeleteObjects 批次刪除
         * Given 空白前綴與有效前綴 "tmp/2026/" 底下有 2 筆物件
         * When 呼叫 deleteFilesByPrefix()
         * Then 空白前綴應拋出 FileStorageException，有效前綴應呼叫一次 deleteObjects 刪除 2 筆物件
         */
        @Test
        void deleteFilesByPrefixGuardsBlankPrefixAndUsesBatchDelete() {
                assertThatThrownBy(() -> adapter.deleteFilesByPrefix("bucket-a", "   "))
                                .isInstanceOf(FileStorageException.class)
                                .hasMessageContaining("無前綴");

                ListObjectsV2Iterable iterable = mock(ListObjectsV2Iterable.class);
                ListObjectsV2Response page = ListObjectsV2Response.builder()
                                .contents(
                                                S3Object.builder().key("tmp/2026/1.bin").size(10L).build(),
                                                S3Object.builder().key("tmp/2026/2.bin").size(20L).build())
                                .build();
                when(iterable.iterator()).thenReturn(List.of(page).iterator());
                when(s3Client.listObjectsV2Paginator(any(ListObjectsV2Request.class))).thenReturn(iterable);
                when(s3Client.deleteObjects(any(DeleteObjectsRequest.class)))
                                .thenReturn(DeleteObjectsResponse.builder().build());

                adapter.deleteFilesByPrefix("bucket-a", "tmp/2026/");

                ArgumentCaptor<DeleteObjectsRequest> captor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
                verify(s3Client).deleteObjects(captor.capture());
                assertThat(captor.getValue().delete().objects()).hasSize(2);
        }

        /**
         * Feature: 依前綴批次刪除部分失敗回報
         * Scenario: S3 deleteObjects 回傳部分物件刪除錯誤時應拋出例外
         * Given S3 deleteObjects 回應包含錯誤清單
         * When 呼叫 deleteFilesByPrefix()
         * Then 應拋出 FileStorageException 並包含失敗物件資訊
         */
        @Test
        void deleteFilesByPrefixThrowsWhenBatchDeleteHasPartialErrors() {
                ListObjectsV2Iterable iterable = mock(ListObjectsV2Iterable.class);
                ListObjectsV2Response page = ListObjectsV2Response.builder()
                                .contents(S3Object.builder().key("tmp/locked.bin").size(10L).build())
                                .build();
                when(iterable.iterator()).thenReturn(List.of(page).iterator());
                when(s3Client.listObjectsV2Paginator(any(ListObjectsV2Request.class))).thenReturn(iterable);
                when(s3Client.deleteObjects(any(DeleteObjectsRequest.class)))
                                .thenReturn(DeleteObjectsResponse.builder()
                                                .errors(S3Error.builder().key("tmp/locked.bin").code("AccessDenied")
                                                                .message("Locked").build())
                                                .build());

                assertThatThrownBy(() -> adapter.deleteFilesByPrefix("bucket-a", "tmp/"))
                                .isInstanceOf(FileStorageException.class)
                                .hasMessageContaining("tmp/locked.bin");
        }

        /**
         * Feature: 預簽名上傳與下載／預覽 URL 簽發
         * Scenario: 產生單檔 PUT 預簽名與預覽模式 GET 預簽名（含中文檔名 RFC 5987 與 UTF-8 Content-Type）
         * Given 有效 Bucket、中文檔名 "說明書 v1.md" 與 10 分鐘時效
         * When 分別呼叫 getPresignedUploadUrl()、預覽與下載模式的 getPresignedDownloadUrl()
         * Then 皆應產出含 SigV4 簽章的 URL，且預覽 URL 應包含 inline 與 text/markdown charset=utf-8
         */
        @Test
        void presignedUrlsIncludeSigV4AndUtf8PreviewHeaders() {
                String putUrl = adapter.getPresignedUploadUrl("bucket-a", "docs/manual.md", 10);
                String previewUrl = adapter.getPresignedDownloadUrl("bucket-a", "docs/manual.md", "說明書 v1.md", null,
                                false, 10);
                String downloadUrl = adapter.getPresignedDownloadUrl("bucket-a", "docs/manual.md", "說明書 v1.md", null,
                                true, 10);

                assertThat(putUrl)
                                .startsWith("http://localhost:9000/bucket-a/docs/manual.md")
                                .contains("X-Amz-Algorithm=AWS4-HMAC-SHA256");
                assertThat(previewUrl)
                                .contains("response-content-disposition=inline")
                                .contains("filename%2A%3DUTF-8%27%27")
                                .contains("response-content-type=text%2Fmarkdown%3B%20charset%3Dutf-8");
                assertThat(downloadUrl)
                                .contains("response-content-disposition=attachment")
                                .doesNotContain("response-content-type=");
        }

        /**
         * Feature: 大檔案分段上傳完整生命週期
         * Scenario: 初始化分段上傳、簽發分段 URL、依序號排序合併分段與中止上傳
         * Given 未排序的分段 ETag Map（part 2 與 part 1）
         * When 執行
         * initiateMultipartUpload、getPresignedUploadPartUrl、completeMultipartUpload 與
         * abortMultipartUpload
         * Then 初始化應帶入自動推導之 Content-Type，合併請求之 CompletedPart 應依 partNumber 遞增排序
         */
        @Test
        void multipartUploadLifecycleWorksEndToEnd() {
                when(s3Client.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("upload-xyz").build());

                String uploadId = adapter.initiateMultipartUpload("bucket-a", "videos/demo.json");
                assertThat(uploadId).isEqualTo("upload-xyz");

                ArgumentCaptor<CreateMultipartUploadRequest> initCaptor = ArgumentCaptor
                                .forClass(CreateMultipartUploadRequest.class);
                verify(s3Client).createMultipartUpload(initCaptor.capture());
                assertThat(initCaptor.getValue().contentType()).isEqualTo("application/json; charset=utf-8");

                String partUrl = adapter.getPresignedUploadPartUrl("bucket-a", "videos/demo.json", uploadId, 1, 15);
                assertThat(partUrl)
                                .contains("partNumber=1")
                                .contains("uploadId=upload-xyz")
                                .contains("X-Amz-Signature=");

                Map<Integer, String> unsortedParts = new LinkedHashMap<>();
                unsortedParts.put(2, "\"etag-2\"");
                unsortedParts.put(1, " \"etag-1\" ");
                adapter.completeMultipartUpload("bucket-a", "videos/demo.json", uploadId, unsortedParts);

                ArgumentCaptor<CompleteMultipartUploadRequest> completeCaptor = ArgumentCaptor
                                .forClass(CompleteMultipartUploadRequest.class);
                verify(s3Client).completeMultipartUpload(completeCaptor.capture());
                List<CompletedPart> parts = completeCaptor.getValue().multipartUpload().parts();
                assertThat(parts).extracting(CompletedPart::partNumber).containsExactly(1, 2);
                assertThat(parts).extracting(CompletedPart::eTag).containsExactly("\"etag-1\"", "\"etag-2\"");

                adapter.abortMultipartUpload("bucket-a", "videos/demo.json", uploadId);
                ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor
                                .forClass(AbortMultipartUploadRequest.class);
                verify(s3Client).abortMultipartUpload(abortCaptor.capture());
                assertThat(abortCaptor.getValue().uploadId()).isEqualTo("upload-xyz");
        }
}
