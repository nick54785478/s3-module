package com.example.module.presentation.controller;

import com.example.module.application.command.BindFileCommand;
import com.example.module.application.command.CloneFileCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.command.StoreFileCommand;
import com.example.module.application.dto.FileContentGottenResult;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.FileListSearchedResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.port.in.BindFileUseCase;
import com.example.module.application.port.in.CloneFileUseCase;
import com.example.module.application.port.in.DeleteFileUseCase;
import com.example.module.application.port.in.GeneratePresignedUrlUseCase;
import com.example.module.application.port.in.GetFileUseCase;
import com.example.module.application.port.in.UploadFileUseCase;
import com.example.module.application.query.GetFileQuery;
import com.example.module.application.query.GetPresignedDownloadQuery;
import com.example.module.application.query.ListFilesQuery;
import com.example.module.presentation.assembler.FileStorageResourceAssembler;
import com.example.module.presentation.resource.in.BindFileResource;
import com.example.module.presentation.resource.in.CloneFileResource;
import com.example.module.presentation.resource.in.ConfirmFileUploadResource;
import com.example.module.presentation.resource.in.GeneratePresignedUploadResource;
import com.example.module.presentation.resource.in.GenerateStagingPresignedUploadResource;
import com.example.module.presentation.resource.out.ErrorOccurredResource;
import com.example.module.presentation.resource.out.FileBoundResource;
import com.example.module.presentation.resource.out.FileClonedResource;
import com.example.module.presentation.resource.out.FileListedResource;
import com.example.module.presentation.resource.out.FileRetrievedResource;
import com.example.module.presentation.resource.out.FileUploadedResource;
import com.example.module.presentation.resource.out.PresignedUrlGeneratedResource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 檔案儲存 REST API 控制器 (Presentation Layer - Inbound Adapter)。
 * <p>
 * 提供單檔上傳、中繼資料查詢、串流下載、分頁列舉、預簽名上傳／下載、複製與刪除等標準檔案儲存端點。
 */
@Tag(name = "File Storage", description = "單檔上傳、下載、查詢、分頁列舉、複製、刪除與預簽名連結 API")
@RestController
@RequestMapping("/api/v1/files")
@RequiredArgsConstructor
public class FileStorageController {

    private final UploadFileUseCase uploadFileUseCase;
    private final GetFileUseCase getFileUseCase;
    private final DeleteFileUseCase deleteFileUseCase;
    private final CloneFileUseCase cloneFileUseCase;
    private final GeneratePresignedUrlUseCase generatePresignedUrlUseCase;
    private final BindFileUseCase bindFileUseCase;
    private final FileStorageResourceAssembler assembler;

    /**
     * 單檔直接上傳至 S3 並保存中繼資料。
     *
     * @param file     上傳檔案
     * @param tenantId 租戶識別碼（選填）
     * @param bucket   目標 Bucket 名稱（選填，未填時採用 {@code s3.default-bucket}）
     * @return 上傳完成回應載體
     */
    @Operation(summary = "單檔上傳", description = "透過 multipart/form-data 將檔案直接上傳至 S3 並於資料庫保存 ACTIVE 狀態中繼資料。")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "上傳成功"),
            @ApiResponse(responseCode = "400", description = "請求參數不合法",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "底層 S3 儲存體操作失敗或 Bucket 尚未建立",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public FileUploadedResource uploadFile(
            @Parameter(description = "欲上傳之檔案", required = true) @RequestPart("file") MultipartFile file,
            @Parameter(description = "所屬租戶識別碼（選填，預設 default）", example = "tenant-a")
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @Parameter(description = "目標 Bucket 名稱（選填，未填時採用 s3.default-bucket 設定值 s3-test-bucket；須先手動建立）", example = "s3-test-bucket")
            @RequestParam(value = "bucket", required = false) String bucket) {
        StoreFileCommand command = assembler.toStoreCommand(tenantId, bucket, file);
        FileGottenResult result = uploadFileUseCase.uploadFile(command);
        return assembler.toUploadedResource(result);
    }

    /**
     * 單桶微服務專用單檔上傳：固定上傳至 Application Service 注入之預設 Bucket（{@code s3.default-bucket}），
     * 同時支援傳入 {@code tenantId} 等請求參數。
     *
     * @param file     上傳檔案
     * @param tenantId 所屬租戶識別碼（選填，未填時預設為 {@code default}）
     * @return 上傳完成回應載體
     */
    @Operation(summary = "單桶專用上傳（固定 Bucket，支援傳入租戶參數）",
            description = "適用於僅使用單一 Bucket 的微服務情境：API 不開放傳入 bucket，固定由 Application Service 導向 s3.default-bucket（s3-test-bucket），但仍支援傳入 tenantId 進行多租戶路徑隔離（未填預設 default）。")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "上傳成功"),
            @ApiResponse(responseCode = "502", description = "底層 S3 儲存體操作失敗或預設 Bucket 尚未手動建立",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping(value = "/default", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public FileUploadedResource uploadFileToDefaultBucket(
            @Parameter(description = "欲上傳之檔案", required = true) @RequestPart("file") MultipartFile file,
            @Parameter(description = "所屬租戶識別碼（選填，預設 default）", example = "tenant-a")
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        StoreFileCommand command = assembler.toDefaultStoreCommand(tenantId, file);
        FileGottenResult result = uploadFileUseCase.uploadFileToDefaultBucket(command);
        return assembler.toUploadedResource(result);
    }

    /**
     * 依檔案識別碼查詢檔案中繼資料。
     *
     * @param fileId 檔案唯一識別碼
     * @return 檔案中繼資料回應載體
     */
    @Operation(summary = "查詢檔案中繼資料", description = "依據 fileId 查詢檔案於 S3 的儲存位置、大小與狀態資訊。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案中繼資料",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @GetMapping("/{fileId}")
    public FileRetrievedResource getFileMetadata(
            @Parameter(description = "檔案唯一識別碼", required = true, example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable String fileId) {
        FileGottenResult result = getFileUseCase.getFileMetadata(new GetFileQuery(fileId));
        return assembler.toRetrievedResource(result);
    }

    /**
     * 依檔案識別碼串流下載檔案內容。
     *
     * @param fileId   檔案唯一識別碼
     * @param download {@code true} 為附件下載（預設）；{@code false} 為瀏覽器內預覽
     * @return 含串流內容與 RFC 5987 UTF-8 檔名標頭的 HTTP 回應
     */
    @Operation(summary = "串流下載或預覽檔案內容", description = "由後端代理從 S3 串流讀取檔案內容並回傳 RFC 5987 UTF-8 檔名標頭。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "成功回傳檔案串流"),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "底層 S3 讀取失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @GetMapping("/{fileId}/content")
    public ResponseEntity<Resource> downloadFile(
            @Parameter(description = "檔案唯一識別碼", required = true) @PathVariable String fileId,
            @Parameter(description = "是否以附件下載（true: attachment, false: inline 預覽）", example = "true")
            @RequestParam(value = "download", defaultValue = "true") boolean download) {
        FileContentGottenResult contentResult = getFileUseCase.downloadFile(new GetFileQuery(fileId));
        FileGottenResult metadata = contentResult.metadata();

        String dispositionType = download ? "attachment" : "inline";
        String encodedFileName = URLEncoder.encode(metadata.originalFileName(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        MediaType mediaType = parseMediaTypeOrDefault(metadata.contentType());

        ResponseEntity.BodyBuilder responseBuilder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, dispositionType + "; filename*=UTF-8''" + encodedFileName)
                .contentType(mediaType);
        if (metadata.contentLength() != null) {
            responseBuilder.contentLength(metadata.contentLength());
        }
        return responseBuilder.body(new InputStreamResource(contentResult.content()));
    }

    /**
     * 分頁列舉 Bucket 中符合前綴的檔案鍵值。
     *
     * @param bucket     Bucket 名稱（選填，未填時採用 {@code s3.default-bucket}）
     * @param prefix     前綴篩選（選填）
     * @param startAfter 游標起始鍵值（選填）
     * @param maxKeys    單頁最大筆數（預設 50）
     * @return 分頁清單回應載體
     */
    @Operation(summary = "分頁列舉 S3 檔案鍵值", description = "透過 S3 ListObjectsV2 依前綴與游標分頁查詢 Bucket 內檔案鍵值。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "400", description = "請求參數不合法",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "底層 S3 列舉失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @GetMapping
    public FileListedResource listFiles(
            @Parameter(description = "目標 Bucket 名稱（選填，未填時採用 s3.default-bucket 設定值 s3-test-bucket；須先手動建立）", example = "s3-test-bucket")
            @RequestParam(value = "bucket", required = false) String bucket,
            @Parameter(description = "檔案前綴篩選條件", example = "tenant-a/2026/")
            @RequestParam(value = "prefix", required = false) String prefix,
            @Parameter(description = "上一頁最後一筆檔案鍵值（分頁游標）")
            @RequestParam(value = "startAfter", required = false) String startAfter,
            @Parameter(description = "單頁最大筆數", example = "50")
            @RequestParam(value = "maxKeys", defaultValue = "50") int maxKeys) {
        FileListSearchedResult result = getFileUseCase.listFiles(
                new ListFilesQuery(bucket, prefix, startAfter, maxKeys));
        return assembler.toListedResource(result);
    }

    /**
     * 簽發供客戶端直傳用的預簽名上傳網址（HTTP PUT）。
     *
     * @param resource 預簽名上傳請求載體
     * @return 預簽名網址回應載體
     */
    @Operation(summary = "申請預簽名上傳網址（PUT）",
            description = "建立 PENDING_UPLOAD 狀態中繼資料並回傳具時效性的 SigV4 預簽名上傳連結，供前端直接 PUT 檔案至 S3。")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "簽發成功"),
            @ApiResponse(responseCode = "400", description = "請求參數驗證失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "Bucket 尚未建立或簽發失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping("/presigned-upload")
    @ResponseStatus(HttpStatus.CREATED)
    public PresignedUrlGeneratedResource generatePresignedUploadUrl(
            @Valid @RequestBody GeneratePresignedUploadResource resource) {
        GeneratePresignedUploadCommand command = assembler.toGeneratePresignedUploadCommand(resource);
        PresignedUrlGottenResult result = generatePresignedUrlUseCase.generatePresignedUploadUrl(command);
        return assembler.toPresignedUrlResource(result);
    }

    /**
     * 確認客戶端已透過預簽名網址完成上傳，更新中繼資料狀態為 {@code ACTIVE}。
     *
     * @param fileId   檔案唯一識別碼
     * @param resource 確認請求載體（可省略）
     * @return 更新後的檔案中繼資料回應載體
     */
    @Operation(summary = "確認預簽名上傳完成", description = "檢查 S3 物件是否已實際存在，並將中繼資料由 PENDING_UPLOAD 更新為 ACTIVE。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "確認成功"),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案中繼資料",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "S3 尚未找到對應檔案或檢核失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping("/{fileId}/confirm")
    public FileRetrievedResource confirmPresignedUpload(
            @Parameter(description = "檔案唯一識別碼", required = true) @PathVariable String fileId,
            @Valid @RequestBody(required = false) ConfirmFileUploadResource resource) {
        Long contentLength = resource != null ? resource.contentLength() : null;
        FileGottenResult result = uploadFileUseCase.confirmPresignedUpload(fileId, contentLength);
        return assembler.toRetrievedResource(result);
    }

    /**
     * 兩段式檔案上傳（階段一）：簽發僅限寫入暫存區（Temp Bucket）的預簽名上傳網址（HTTP PUT）。
     *
     * @param resource 暫存區預簽名上傳請求載體
     * @return 預簽名網址回應載體（包含 {@code fileId} 與暫存區 PUT URL）
     */
    @Operation(summary = "兩段式上傳（階段一）：申請暫存區預簽名上傳網址",
            description = "建立 PENDING_UPLOAD 狀態中繼資料並簽發僅限寫入暫存區（s3.temp-bucket）的預簽名 PUT 連結，供前端先行直傳暫存檔。")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "簽發成功"),
            @ApiResponse(responseCode = "400", description = "請求參數驗證失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "暫存區 Bucket 尚未建立或簽發失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping("/staging/presigned-upload")
    @ResponseStatus(HttpStatus.CREATED)
    public PresignedUrlGeneratedResource generateStagingPresignedUploadUrl(
            @Valid @RequestBody GenerateStagingPresignedUploadResource resource) {
        GeneratePresignedUploadCommand command = assembler.toGenerateStagingPresignedUploadCommand(resource);
        PresignedUrlGottenResult result = bindFileUseCase.generateStagingPresignedUploadUrl(command);
        return assembler.toPresignedUrlResource(result);
    }

    /**
     * 兩段式檔案上傳（階段二）：驗證暫存檔並跨桶搬遷晉升至正式區（Formal Bucket），完成綁定與啟用。
     *
     * @param fileId   檔案唯一識別碼
     * @param resource 綁定請求載體（可省略，預設搬遷至 {@code s3.formal-bucket}）
     * @return 綁定完成回應載體
     */
    @Operation(summary = "兩段式上傳（階段二）：正式綁定並搬遷至正式區",
            description = "採三段式短交易與 TCC 狀態機，驗證暫存檔歸屬與存在性後將檔案由 Temp Bucket 跨桶複製至 Formal Bucket、刪除暫存檔並轉為 ACTIVE 狀態；支援冪等呼叫與 FAILED 狀態重試。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "綁定與搬遷成功"),
            @ApiResponse(responseCode = "400", description = "租戶歸屬不符或參數驗證失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案中繼資料",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "暫存檔不存在、正式區 Bucket 未建立或跨桶搬遷失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping("/{fileId}/bind")
    public FileBoundResource bindFile(
            @Parameter(description = "檔案唯一識別碼", required = true) @PathVariable String fileId,
            @Valid @RequestBody(required = false) BindFileResource resource) {
        BindFileCommand command = assembler.toBindCommand(fileId, resource);
        FileGottenResult result = bindFileUseCase.bindFile(command);
        return assembler.toBoundResource(result);
    }

    /**
     * 簽發既有檔案的預簽名下載或預覽網址（HTTP GET）。
     *
     * @param fileId        檔案唯一識別碼
     * @param download      {@code true} 為附件下載；{@code false} 為瀏覽器內預覽（預設）
     * @param expiryMinutes 預簽名有效分鐘數（預設 15）
     * @return 預簽名網址回應載體
     */
    @Operation(summary = "申請預簽名下載或預覽網址（GET）",
            description = "依 fileId 簽發有時效性的 S3 GET 預簽名連結，預覽模式會自動補齊 UTF-8 Content-Type 避免中文亂碼。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "簽發成功"),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @GetMapping("/{fileId}/presigned-url")
    public PresignedUrlGeneratedResource generatePresignedDownloadUrl(
            @Parameter(description = "檔案唯一識別碼", required = true) @PathVariable String fileId,
            @Parameter(description = "true 為強制下載（attachment）；false 為瀏覽器內預覽（inline）", example = "false")
            @RequestParam(value = "download", defaultValue = "false") boolean download,
            @Parameter(description = "預簽名有效分鐘數", example = "15")
            @RequestParam(value = "expiryMinutes", defaultValue = "15") int expiryMinutes) {
        PresignedUrlGottenResult result = generatePresignedUrlUseCase.generatePresignedDownloadUrl(
                new GetPresignedDownloadQuery(fileId, download, expiryMinutes));
        return assembler.toPresignedUrlResource(result);
    }

    /**
     * 複製既有檔案至新檔案識別碼與目標位置。
     *
     * @param fileId   來源檔案唯一識別碼
     * @param resource 複製目標參數（選填）
     * @return 複製完成回應載體
     */
    @Operation(summary = "複製檔案", description = "於 S3 伺服器端直接複製既有檔案（支援同 Bucket 或跨 Bucket），並建立新檔案中繼資料。")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "複製成功"),
            @ApiResponse(responseCode = "404", description = "找不到來源檔案",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "S3 複製操作失敗或目標 Bucket 尚未建立",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @PostMapping("/{fileId}/clone")
    @ResponseStatus(HttpStatus.CREATED)
    public FileClonedResource cloneFile(
            @Parameter(description = "來源檔案唯一識別碼", required = true) @PathVariable String fileId,
            @RequestBody(required = false) CloneFileResource resource) {
        CloneFileCommand command = assembler.toCloneCommand(fileId, resource);
        FileGottenResult result = cloneFileUseCase.cloneFile(command);
        return assembler.toClonedResource(result);
    }

    /**
     * 刪除指定檔案及其持久化中繼資料。
     *
     * @param fileId 檔案唯一識別碼
     */
    @Operation(summary = "刪除檔案", description = "依 fileId 同步刪除 S3 實體物件與資料庫中繼資料。")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "刪除成功"),
            @ApiResponse(responseCode = "404", description = "找不到指定檔案",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
            @ApiResponse(responseCode = "502", description = "S3 刪除操作失敗",
                    content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
    })
    @DeleteMapping("/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFile(
            @Parameter(description = "檔案唯一識別碼", required = true) @PathVariable String fileId) {
        deleteFileUseCase.deleteFile(fileId);
    }

    private MediaType parseMediaTypeOrDefault(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(contentType);
        } catch (IllegalArgumentException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
