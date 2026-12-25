package com.example.module.application.port.in;

import com.example.module.application.command.CompleteMultipartUploadCommand;
import com.example.module.application.command.InitiateMultipartUploadCommand;
import com.example.module.application.dto.MultipartUploadGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.query.GetPresignedUploadPartQuery;

/**
 * 大檔案分段上傳生命週期管理 Inbound Port (Application Layer - UseCase)。
 * <p>
 * 涵蓋初始化分段上傳、簽發各分段 PUT 預簽名網址、合併分段完成上傳與中止清理。
 */
public interface ManageMultipartUploadUseCase {

    /**
     * 初始化分段上傳並建立追蹤工作階段與待上傳物件中繼資料。
     *
     * @param command 初始化分段上傳命令
     * @return 分段上傳工作階段資訊（含 {@code uploadId} 與 {@code fileId}）
     */
    MultipartUploadGottenResult initiateMultipartUpload(InitiateMultipartUploadCommand command);

    /**
     * 為進行中的分段上傳工作階段簽發指定序號（Part）的預簽名上傳網址。
     *
     * @param query 分段預簽名查詢條件
     * @return 該分段專屬的預簽名 PUT 網址結果
     */
    PresignedUrlGottenResult generatePresignedUploadPartUrl(GetPresignedUploadPartQuery query);

    /**
     * 合併所有已上傳分段並將工作階段與中繼資料標記為完成。
     *
     * @param command 完成分段上傳命令（包含各分段序號與 ETag）
     * @return 更新後的分段上傳工作階段結果
     */
    MultipartUploadGottenResult completeMultipartUpload(CompleteMultipartUploadCommand command);

    /**
     * 中止分段上傳，釋放 S3 暫存分段空間並更新工作階段與中繼資料為 {@code ABORTED}。
     *
     * @param uploadId 分段上傳識別碼
     */
    void abortMultipartUpload(String uploadId);
}
