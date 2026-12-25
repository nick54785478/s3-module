package com.example.module.application.exception;

/**
 * 找不到目標檔案或分段上傳工作階段例外 (Application Layer)。
 * <p>
 * 當查詢、下載、複製、刪除或操作分段上傳時，無法於中繼資料儲存庫找到對應識別碼即拋出此例外。
 */
public class FileNotFoundException extends RuntimeException {

    /**
     * 以錯誤訊息建立例外。
     *
     * @param message 找不到目標資源的說明訊息
     */
    public FileNotFoundException(String message) {
        super(message);
    }
}
