package com.example.module.infrastructure.helper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

import com.example.module.infrastructure.helper.ObjectKeyHelper;

/**
 * {@link ObjectKeyHelper} 單元測試。
 */
class ObjectKeyHelperTest {

    /**
     * Feature: S3 Object Key 結構化產生
     * Scenario: 以建立時間與合法租戶、中文檔名產生 Object Key
     * Given 指定 tenantId 為 "tenant-a"、fileId 為 "f100"、檔名為 "季度報告 2026.pdf" 與固定建立時間
     * 2026-12-24
     * When 呼叫 ObjectKeyHelper.generateKey()
     * Then 應以建立時間作為日期分層並保留中文與合法副檔名
     */
    @Test
    void generateKeyUsesCreatedAtAndPreservesSafeCharacters() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 24, 23, 59, 59);

        String key = ObjectKeyHelper.generateKey("tenant-a", "f100", "季度報告 2026.pdf", createdAt);

        assertThat(key).isEqualTo("tenant-a/2026/12/24/f100_季度報告_2026.pdf");
    }

    /**
     * Feature: S3 Object Key 預設值回退
     * Scenario: 當租戶與檔名皆為空白時套用安全預設值
     * Given tenantId 為空白字串且 originalFileName 為 null
     * When 呼叫 ObjectKeyHelper.generateKey()
     * Then 租戶路徑應回退為 "default" 且檔名應回退為 "unnamed"
     */
    @Test
    void generateKeyFallsBackToDefaultsWhenTenantOrNameIsBlank() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 5, 8, 0);

        String key = ObjectKeyHelper.generateKey("   ", "id-1", null, createdAt);

        assertThat(key).isEqualTo("default/2026/01/05/id-1_unnamed");
    }

    /**
     * Feature: 檔名路徑穿越安全消毒
     * Scenario: 傳入含 Unix / Windows 目錄穿越與雙點符號的惡意檔名
     * Given 惡意檔名包含 "../../etc/passwd"、"C:\\temp\\..\\evil.sh"、".." 與 "."
     * When 呼叫 ObjectKeyHelper.sanitizeName()
     * Then 應剝離所有目錄前綴與連續雙點，確保不會產生路徑穿越風險
     */
    @Test
    void sanitizeNameNeutralizesPathTraversalPatterns() {
        assertThat(ObjectKeyHelper.sanitizeName("../../etc/passwd")).isEqualTo("passwd");
        assertThat(ObjectKeyHelper.sanitizeName("C:\\temp\\..\\evil.sh")).isEqualTo("evil.sh");
        assertThat(ObjectKeyHelper.sanitizeName("..")).isEqualTo("unnamed");
        assertThat(ObjectKeyHelper.sanitizeName(".")).isEqualTo("unnamed");
        assertThat(ObjectKeyHelper.sanitizeName("a..b.txt")).isEqualTo("a_b.txt");
    }
}
