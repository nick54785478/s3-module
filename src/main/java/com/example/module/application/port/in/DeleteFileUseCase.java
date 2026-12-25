package com.example.module.application.port.in;

/**
 * 刪除檔案 Inbound Port (Application Layer - UseCase)。
 */
public interface DeleteFileUseCase {

    /**
     * 依檔案識別碼同時刪除底層 S3 實體物件與對應中繼資料紀錄。
     *
     * @param fileId 檔案唯一識別碼
     */
    void deleteFile(String fileId);
}
