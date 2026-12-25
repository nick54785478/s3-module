package com.example.module.application.exception;

/**
 * 檔案儲存操作例外 (Application Layer)。
 * <p>
 * 用於封裝底層物件儲存體（如 AWS S3、MinIO、RustFS 等）在執行上傳、下載、刪除、複製
 * 或分段上傳過程中發生的非預期錯誤，避免底層 SDK 例外直接洩漏至上層業務或表現層。
 */
public class FileStorageException extends RuntimeException {

    /**
     * 以錯誤訊息建立檔案儲存例外。
     *
     * @param message 錯誤說明訊息
     */
    public FileStorageException(String message) {
        super(message);
    }

    /**
     * 以錯誤訊息與原始例外原因建立檔案儲存例外。
     *
     * @param message 錯誤說明訊息
     * @param cause   底層原始例外
     */
    public FileStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
