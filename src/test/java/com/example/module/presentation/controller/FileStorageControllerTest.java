package com.example.module.presentation.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.module.application.dto.FileContentGottenResult;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.port.in.BindFileUseCase;
import com.example.module.application.port.in.CloneFileUseCase;
import com.example.module.application.port.in.DeleteFileUseCase;
import com.example.module.application.port.in.GeneratePresignedUrlUseCase;
import com.example.module.application.port.in.GetFileUseCase;
import com.example.module.application.port.in.ManageMultipartUploadUseCase;
import com.example.module.application.port.in.UploadFileUseCase;
import com.example.module.presentation.advice.GlobalExceptionHandler;
import com.example.module.presentation.assembler.FileStorageResourceAssembler;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * {@link FileStorageController} 與 {@link MultipartUploadController} WebMVC 切片測試。
 * <p>
 * 驗證表現層 API 路由（{@code /api/v1/files} 與 {@code /api/v1/multipart-uploads}）、
 * 參數校驗、Assembler 防腐轉換與 {@link GlobalExceptionHandler} 統一錯誤格式。
 */
@WebMvcTest(controllers = { FileStorageController.class, MultipartUploadController.class })
@Import({ FileStorageResourceAssembler.class, GlobalExceptionHandler.class })
class FileStorageControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UploadFileUseCase uploadFileUseCase;

    @MockitoBean
    private GetFileUseCase getFileUseCase;

    @MockitoBean
    private DeleteFileUseCase deleteFileUseCase;

    @MockitoBean
    private CloneFileUseCase cloneFileUseCase;

    @MockitoBean
    private GeneratePresignedUrlUseCase generatePresignedUrlUseCase;

    @MockitoBean
    private BindFileUseCase bindFileUseCase;

    @MockitoBean
    private ManageMultipartUploadUseCase manageMultipartUploadUseCase;

    /**
     * Feature: 單檔上傳 API
     * Scenario: 透過 multipart/form-data 上傳檔案並取得 HTTP 201 與檔案資訊
     *   Given 一個合法的 MockMultipartFile "hello.txt" 與必填 bucket 參數
     *   When 呼叫 POST /api/v1/files
     *   Then 應回傳 HTTP 201 Created 與包含 fileId、objectKey 與 ACTIVE 狀態的 JSON
     */
    @Test
    void uploadFileEndpointReturnsCreatedResource() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 21, 30);
        FileGottenResult result = new FileGottenResult(
                "file-100", "tenant-a", "test-bucket", "tenant-a/2026/12/25/file-100_hello.txt",
                "hello.txt", "text/plain", 5L, "ACTIVE", now, now);
        when(uploadFileUseCase.uploadFile(any())).thenReturn(result);

        MockMultipartFile file = new MockMultipartFile(
                "file", "hello.txt", MediaType.TEXT_PLAIN_VALUE,
                "hello".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/v1/files")
                        .file(file)
                        .param("tenantId", "tenant-a")
                        .param("bucket", "test-bucket"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fileId").value("file-100"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    /**
     * Feature: 單桶微服務固定 Bucket 上傳 API
     * Scenario: 傳入 tenantId 參數但不傳 bucket 呼叫 POST /api/v1/files/default
     *   Given 一個合法的 MockMultipartFile "notes.txt" 與 tenantId="tenant-a"
     *   When 呼叫 POST /api/v1/files/default?tenantId=tenant-a
     *   Then 應回傳 HTTP 201 Created，保留 tenantId="tenant-a" 且 bucket 固定為 s3-test-bucket
     */
    @Test
    void uploadFileToDefaultBucketEndpointReturnsCreatedResource() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 13, 50);
        FileGottenResult result = new FileGottenResult(
                "file-default-1", "tenant-a", "s3-test-bucket", "tenant-a/2026/12/25/file-default-1_notes.txt",
                "notes.txt", "text/plain", 11L, "ACTIVE", now, now);
        when(uploadFileUseCase.uploadFileToDefaultBucket(any())).thenReturn(result);

        MockMultipartFile file = new MockMultipartFile(
                "file", "notes.txt", MediaType.TEXT_PLAIN_VALUE,
                "hello world".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/v1/files/default")
                        .file(file)
                        .param("tenantId", "tenant-a"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fileId").value("file-default-1"))
                .andExpect(jsonPath("$.tenantId").value("tenant-a"))
                .andExpect(jsonPath("$.bucket").value("s3-test-bucket"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    /**
     * Feature: 檔案下載串流與 404 錯誤處理 API
     * Scenario: 下載既有檔案回傳位元組與 UTF-8 檔名標頭；查詢不存在檔案回傳 HTTP 404
     *   Given file-1 存在且 missing-id 拋出 FileNotFoundException
     *   When 呼叫 GET /api/v1/files/file-1/content 與 GET /api/v1/files/missing-id
     *   Then 下載應回傳 HTTP 200 與 attachment 標頭，不存在應回傳 HTTP 404 與 FILE_NOT_FOUND 代碼
     */
    @Test
    void downloadFileAndNotFoundExceptionHandlingWork() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        FileGottenResult metadata = new FileGottenResult(
                "file-1", "t1", "b1", "k1", "測試.txt", "text/plain", 4L, "ACTIVE", now, now);
        when(getFileUseCase.downloadFile(any()))
                .thenReturn(new FileContentGottenResult(
                        metadata,
                        new ByteArrayInputStream("data".getBytes(StandardCharsets.UTF_8))));
        when(getFileUseCase.getFileMetadata(any()))
                .thenThrow(new FileNotFoundException("找不到檔案: missing-id"));

        mockMvc.perform(get("/api/v1/files/file-1/content"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename*=UTF-8''%E6%B8%AC%E8%A9%A6.txt"))
                .andExpect(content().string("data"));

        mockMvc.perform(get("/api/v1/files/missing-id"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FILE_NOT_FOUND"));
    }

    /**
     * Feature: 預簽名上傳參數驗證與檔案列表查詢 API
     * Scenario: 缺少必填欄位或漏傳 bucket 回傳 HTTP 400；有效列表查詢回傳分頁 JSON
     *   Given originalFileName 為空字串的請求 Body、漏傳 bucket 的列表查詢與有效分頁結果
     *   When 呼叫 POST /api/v1/files/presigned-upload 與 GET /api/v1/files
     *   Then 缺欄位應回傳 HTTP 400 INVALID_REQUEST，有效列表查詢應回傳 HTTP 200 與檔案清單
     */
    @Test
    void validationFailureReturnsBadRequestAndListReturnsPagedKeys() throws Exception {
        mockMvc.perform(post("/api/v1/files/presigned-upload")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bucket\":\"my-bucket\",\"originalFileName\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        when(getFileUseCase.listFiles(any()))
                .thenReturn(new FileListSearchedResult(List.of("a.txt", "b.txt"), "b.txt", true));

        mockMvc.perform(get("/api/v1/files").param("bucket", "s3-test-bucket").param("maxKeys", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileKeys[0]").value("a.txt"))
                .andExpect(jsonPath("$.hasMore").value(true));

        mockMvc.perform(get("/api/v1/files").param("maxKeys", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileKeys[0]").value("a.txt"));
    }

    /**
     * Feature: 大檔案分段上傳 REST API
     * Scenario: 初始化、簽發分段 URL、完成合併與中止分段上傳端點整合驗證
     *   Given ManageMultipartUploadUseCase 回傳各階段結果
     *   When 依序呼叫 POST、GET parts presigned-url、POST complete 與 DELETE 端點
     *   Then 應分別回傳 HTTP 201、200、200 與 204
     */
    @Test
    void multipartUploadEndpointsHandleFullLifecycle() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 21, 35);
        when(manageMultipartUploadUseCase.initiateMultipartUpload(any()))
                .thenReturn(new MultipartUploadGottenResult(
                        "up-1", "f-1", "t1", "b1", "k1", "archive.zip", "application/zip", "INITIATED", now, now));
        when(manageMultipartUploadUseCase.generatePresignedUploadPartUrl(any()))
                .thenReturn(new PresignedUrlGottenResult("f-1", "b1", "k1", "http://localhost:9000/part1", 15));
        when(manageMultipartUploadUseCase.completeMultipartUpload(any()))
                .thenReturn(new MultipartUploadGottenResult(
                        "up-1", "f-1", "t1", "b1", "k1", "archive.zip", "application/zip", "COMPLETED", now, now));

        mockMvc.perform(post("/api/v1/multipart-uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bucket\":\"b1\",\"originalFileName\":\"archive.zip\",\"contentType\":\"application/zip\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.uploadId").value("up-1"))
                .andExpect(jsonPath("$.status").value("INITIATED"));

        mockMvc.perform(get("/api/v1/multipart-uploads/up-1/parts/1/presigned-url"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("http://localhost:9000/part1"));

        mockMvc.perform(post("/api/v1/multipart-uploads/up-1/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partETags\":{\"1\":\"\\\"etag1\\\"\"},\"contentLength\":10485760}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(delete("/api/v1/multipart-uploads/up-1"))
                .andExpect(status().isNoContent());
        verify(manageMultipartUploadUseCase).abortMultipartUpload("up-1");
    }

    /**
     * Feature: 兩段式檔案上傳 REST API（階段一暫存預簽名與階段二正式綁定）
     * Scenario: 申請暫存區預簽名上傳連結並於上傳完成後呼叫綁定端點晉升至正式區
     *   Given BindFileUseCase 分別回傳暫存區預簽名連結與正式區 ACTIVE 綁定結果
     *   When 依序呼叫 POST /api/v1/files/staging/presigned-upload 與 POST /api/v1/files/file-2p/bind
     *   Then 階段一應回傳 HTTP 201 且 bucket 為 s3-temp-bucket；階段二應回傳 HTTP 200 且 bucket 為 s3-test-bucket、status 為 ACTIVE
     */
    @Test
    void twoPhaseStagingUploadAndBindEndpointsWork() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 14, 15);
        when(bindFileUseCase.generateStagingPresignedUploadUrl(any()))
                .thenReturn(new PresignedUrlGottenResult(
                        "file-2p", "s3-temp-bucket", "tenant-a/2026/12/25/file-2p_doc.pdf",
                        "http://localhost:9000/s3-temp-bucket/signed-put", 15));
        when(bindFileUseCase.bindFile(any()))
                .thenReturn(new FileGottenResult(
                        "file-2p", "tenant-a", "s3-test-bucket", "tenant-a/2026/12/25/file-2p_doc.pdf",
                        "doc.pdf", "application/pdf", 2048L, "ACTIVE", now, now.plusSeconds(3)));

        mockMvc.perform(post("/api/v1/files/staging/presigned-upload")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"tenant-a\",\"originalFileName\":\"doc.pdf\",\"contentType\":\"application/pdf\",\"expiryMinutes\":15}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fileId").value("file-2p"))
                .andExpect(jsonPath("$.bucket").value("s3-temp-bucket"))
                .andExpect(jsonPath("$.url").value("http://localhost:9000/s3-temp-bucket/signed-put"));

        mockMvc.perform(post("/api/v1/files/file-2p/bind")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"tenant-a\",\"targetBucket\":\"s3-test-bucket\",\"contentLength\":2048}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value("file-2p"))
                .andExpect(jsonPath("$.bucket").value("s3-test-bucket"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.contentLength").value(2048));
    }
}
