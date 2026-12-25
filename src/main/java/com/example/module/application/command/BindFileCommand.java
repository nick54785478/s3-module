package com.example.module.application.command;

/**
 * 兩段式檔案綁定命令 (Application Layer - Command)。
 * <p>
 * 對應兩段式上傳模式的階段二（表單提交／正式綁定）：驗證暫存區檔案歸屬與存在性後，
 * 將檔案由暫存區（Temp Bucket）跨桶搬遷晉升至正式區（Formal Bucket）並更新中繼資料狀態為 {@code ACTIVE}。
 *
 * @param fileId        檔案唯一識別碼（階段一核發預簽名網址時回傳之識別碼，必填）
 * @param tenantId      請求方租戶識別碼（選填；若有傳入須與中繼資料一致以防止跨租戶越權綁定）
 * @param targetBucket  目標正式 Bucket 名稱（選填；未填時採用 Application Service 注入之 {@code s3.formal-bucket}）
 * @param contentLength 實際上傳檔案大小（位元組，選填）
 */
public record BindFileCommand(
        String fileId,
        String tenantId,
        String targetBucket,
        Long contentLength
) {
}
