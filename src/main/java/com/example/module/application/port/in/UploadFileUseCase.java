package com.example.module.application.port.in;

import com.example.module.application.command.StoreFileCommand;
import com.example.module.application.dto.FileGottenResult;

/**
 * 上傳檔案與確認預簽名上傳 Inbound Port (Application Layer - UseCase)。
 * <p>
 * 負責協調檔案上傳至底層 S3 儲存體並保存檔案中繼資料至持久化儲存庫。
 */
public interface UploadFileUseCase {

    /**
     * 執行單檔上傳並記錄中繼資料。
     *
     * @param command 純 Java 檔案上傳命令
     * @return 上傳完成後的檔案中繼資料結果
     */
    FileGottenResult uploadFile(StoreFileCommand command);

    /**
     * 單桶微服務專用上傳：固定上傳至 Application Service 注入之預設 Bucket（{@code s3.default-bucket}），
     * 同時保留傳入 {@code tenantId} 等請求參數之能力（未填租戶時預設為 {@code default}）。
     *
     * @param command 純 Java 檔案上傳命令（將保留 {@code tenantId} 並忽略命令內之 {@code bucket}，固定使用 {@code s3.default-bucket}）
     * @return 上傳完成後的檔案中繼資料結果
     */
    FileGottenResult uploadFileToDefaultBucket(StoreFileCommand command);

    /**
     * 確認預簽名上傳已完成（檢核 S3 物件存在性並將狀態更新為 {@code ACTIVE}）。
     *
     * @param fileId        檔案唯一識別碼
     * @param contentLength 實際上傳位元組大小（選填）
     * @return 更新後的檔案中繼資料結果
     */
    FileGottenResult confirmPresignedUpload(String fileId, Long contentLength);
}
