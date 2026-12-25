package com.example.module.infrastructure.helper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 物件儲存路徑（Object Key）統一推導與安全消毒輔助工具 (Infrastructure Layer)。
 * <p>
 * 保證所有模組（上傳、分段上傳、綁定、刪除、下載、對帳）使用完全一致的路徑推導規則：
 * <ul>
 * <li>嚴格以建立時間（{@code createdAt}）為日期分層基準，避免跨日 Date Drift 導致 404。</li>
 * <li>對租戶名稱與原始檔名進行路徑穿越（Path Traversal）與非法字元消毒。</li>
 * </ul>
 */
public final class ObjectKeyHelper {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private ObjectKeyHelper() {
    }

    /**
     * 安全產生結構化 S3 Object Key。
     * <p>
     * 產生格式：{@code {safeTenantId}/{yyyy/MM/dd}/{fileId}_{safeFileName}}
     *
     * @param tenantId         租戶識別碼（若為空白則回退為 {@code default}）
     * @param fileId           檔案唯一識別碼
     * @param originalFileName 原始檔名（若為空白則回退為 {@code unnamed}）
     * @param createdAt        建立時間（若為 null 則取當前系統時間）
     * @return 結構化且經安全消毒的 S3 Object Key
     */
    public static String generateKey(String tenantId, String fileId, String originalFileName, LocalDateTime createdAt) {
        String safeTenant = isNotBlank(tenantId) ? sanitizeName(tenantId) : "default";
        LocalDateTime dateToUse = (createdAt != null) ? createdAt : LocalDateTime.now();
        String datePath = dateToUse.format(DATE_FORMATTER);
        String safeFileName = sanitizeName(originalFileName);
        return String.format("%s/%s/%s_%s", safeTenant, datePath, fileId, safeFileName);
    }

    /**
     * 檔名或路徑段安全消毒：過濾目錄穿越符號（{@code ..}、{@code /}、{@code \}）與非法特殊字元。
     *
     * @param name 原始檔名或租戶名稱
     * @return 消毒後的安全純名稱（保留英數字、中文、底線、破折號與單點）
     */
    public static String sanitizeName(String name) {
        if (!isNotBlank(name)) {
            return "unnamed";
        }
        String trimmed = name.trim();
        int lastUnixPos = trimmed.lastIndexOf('/');
        int lastWindowsPos = trimmed.lastIndexOf('\\');
        int index = Math.max(lastUnixPos, lastWindowsPos);
        String baseName = (index == -1) ? trimmed : trimmed.substring(index + 1);

        String sanitized = baseName.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]", "_");
        while (sanitized.contains("..")) {
            sanitized = sanitized.replace("..", "_");
        }
        if (sanitized.isEmpty() || ".".equals(sanitized) || sanitized.chars().allMatch(ch -> ch == '_')) {
            return "unnamed";
        }
        return sanitized;
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
