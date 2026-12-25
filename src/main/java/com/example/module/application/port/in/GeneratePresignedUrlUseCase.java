package com.example.module.application.port.in;

import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.dto.PresignedUrlGottenResult;
import com.example.module.application.query.GetPresignedDownloadQuery;

/**
 * 簽發單檔預簽名上傳與下載／預覽網址 Inbound Port (Application Layer - UseCase)。
 */
public interface GeneratePresignedUrlUseCase {

    /**
     * 簽發供客戶端直傳用的預簽名 PUT 網址，並建立 {@code PENDING_UPLOAD} 狀態中繼資料。
     *
     * @param command 簽發預簽名上傳命令
     * @return 預簽名上傳網址結果
     */
    PresignedUrlGottenResult generatePresignedUploadUrl(GeneratePresignedUploadCommand command);

    /**
     * 依既有檔案識別碼簽發預簽名 GET 下載或瀏覽器預覽網址。
     *
     * @param query 預簽名下載查詢條件
     * @return 預簽名下載／預覽網址結果
     */
    PresignedUrlGottenResult generatePresignedDownloadUrl(GetPresignedDownloadQuery query);
}
