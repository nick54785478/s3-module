package com.example.module.presentation.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.module.application.command.CompleteMultipartUploadCommand;
import com.example.module.application.command.InitiateMultipartUploadCommand;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.port.in.ManageMultipartUploadUseCase;
import com.example.module.application.query.GetPresignedUploadPartQuery;
import com.example.module.presentation.assembler.FileStorageResourceAssembler;
import com.example.module.presentation.resource.in.CompleteMultipartUploadResource;
import com.example.module.presentation.resource.in.InitiateMultipartUploadResource;
import com.example.module.presentation.resource.out.ErrorOccurredResource;
import com.example.module.presentation.resource.out.MultipartUploadCompletedResource;
import com.example.module.presentation.resource.out.MultipartUploadInitiatedResource;
import com.example.module.presentation.resource.out.PresignedUrlGeneratedResource;

/**
 * 大檔案分段上傳 REST API 控制器 (Presentation Layer - Inbound Adapter)。
 * <p>
 * 提供分段上傳四階段端點：初始化、簽發分段預簽名上傳網址、合併完成與中止清理。
 */
@Tag(name = "Multipart Upload", description = "大檔案分段上傳（初始化、分段預簽名 PUT、合併完成與中止清理）API")
@RestController
@RequestMapping("/api/v1/multipart-uploads")
@RequiredArgsConstructor
public class MultipartUploadController {

        private final ManageMultipartUploadUseCase manageMultipartUploadUseCase;
        private final FileStorageResourceAssembler assembler;

        /**
         * 初始化大檔案分段上傳並取得 {@code uploadId}。
         *
         * @param resource 初始化分段上傳請求載體
         * @return 初始化完成回應載體
         */
        @Operation(summary = "初始化分段上傳", description = "向 S3 建立 Multipart Upload 工作階段，並於資料庫建立追蹤紀錄與待上傳中繼資料。")
        @ApiResponses({
                        @ApiResponse(responseCode = "201", description = "初始化成功"),
                        @ApiResponse(responseCode = "400", description = "請求參數驗證失敗", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
                        @ApiResponse(responseCode = "502", description = "S3 初始化失敗", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
        })
        @PostMapping
        @ResponseStatus(HttpStatus.CREATED)
        public MultipartUploadInitiatedResource initiateMultipartUpload(
                        @Valid @RequestBody InitiateMultipartUploadResource resource) {
                InitiateMultipartUploadCommand command = assembler.toInitiateMultipartCommand(resource);
                MultipartUploadGottenResult result = manageMultipartUploadUseCase.initiateMultipartUpload(command);
                return assembler.toMultipartInitiatedResource(result);
        }

        /**
         * 簽發特定分段序號（Part）的預簽名上傳網址（HTTP PUT）。
         *
         * @param uploadId      分段上傳識別碼
         * @param partNumber    分段序號（1 ~ 10000）
         * @param expiryMinutes 網址有效分鐘數（預設 15）
         * @return 該分段專屬的預簽名上傳網址回應載體
         */
        @Operation(summary = "簽發分段上傳預簽名網址（UploadPart）", description = "為進行中的分段工作階段簽發指定序號（1 ~ 10000）的 PUT 預簽名連結，供客戶端並行直傳分片。")
        @ApiResponses({
                        @ApiResponse(responseCode = "200", description = "簽發成功"),
                        @ApiResponse(responseCode = "404", description = "找不到指定分段上傳工作階段", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
                        @ApiResponse(responseCode = "502", description = "工作階段狀態非 INITIATED 或簽發失敗", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
        })
        @GetMapping("/{uploadId}/parts/{partNumber}/presigned-url")
        public PresignedUrlGeneratedResource generatePresignedPartUrl(
                        @Parameter(description = "分段上傳識別碼", required = true) @PathVariable String uploadId,
                        @Parameter(description = "分段序號（範圍 1 ~ 10000）", required = true, example = "1") @PathVariable int partNumber,
                        @Parameter(description = "預簽名有效分鐘數", example = "15") @RequestParam(value = "expiryMinutes", defaultValue = "15") int expiryMinutes) {
                PresignedUrlGottenResult result = manageMultipartUploadUseCase.generatePresignedUploadPartUrl(
                                new GetPresignedUploadPartQuery(uploadId, partNumber, expiryMinutes));
                return assembler.toPresignedUrlResource(result);
        }

        /**
         * 合併所有已上傳分段並完成分段上傳作業。
         *
         * @param uploadId 分段上傳識別碼
         * @param resource 包含各分段序號與 ETag 的請求載體
         * @return 合併完成回應載體
         */
        @Operation(summary = "完成合併分段上傳", description = "依 partNumber 排序提交所有分片 ETag 通知 S3 合併完整物件，並更新工作階段為 COMPLETED 與中繼資料為 ACTIVE。")
        @ApiResponses({
                        @ApiResponse(responseCode = "200", description = "合併完成"),
                        @ApiResponse(responseCode = "400", description = "partETags 為空或參數不合法", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
                        @ApiResponse(responseCode = "404", description = "找不到指定分段上傳工作階段", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
                        @ApiResponse(responseCode = "502", description = "S3 合併分段失敗或工作階段狀態錯誤", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
        })
        @PostMapping("/{uploadId}/complete")
        public MultipartUploadCompletedResource completeMultipartUpload(
                        @Parameter(description = "分段上傳識別碼", required = true) @PathVariable String uploadId,
                        @Valid @RequestBody CompleteMultipartUploadResource resource) {
                CompleteMultipartUploadCommand command = assembler.toCompleteMultipartCommand(uploadId, resource);
                MultipartUploadGottenResult result = manageMultipartUploadUseCase.completeMultipartUpload(command);
                return assembler.toMultipartCompletedResource(result);
        }

        /**
         * 中止進行中的分段上傳並清理儲存體暫存分段。
         *
         * @param uploadId 分段上傳識別碼
         */
        @Operation(summary = "中止分段上傳", description = "通知 S3 放棄分段上傳並釋放暫存分片空間，同時標記工作階段與中繼資料為 ABORTED。")
        @ApiResponses({
                        @ApiResponse(responseCode = "204", description = "中止成功"),
                        @ApiResponse(responseCode = "404", description = "找不到指定分段上傳工作階段", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class))),
                        @ApiResponse(responseCode = "502", description = "S3 中止操作失敗或工作階段狀態錯誤", content = @Content(schema = @Schema(implementation = ErrorOccurredResource.class)))
        })
        @DeleteMapping("/{uploadId}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void abortMultipartUpload(
                        @Parameter(description = "分段上傳識別碼", required = true) @PathVariable String uploadId) {
                manageMultipartUploadUseCase.abortMultipartUpload(uploadId);
        }
}
