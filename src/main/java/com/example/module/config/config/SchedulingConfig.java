package com.example.module.config.config;

import com.example.module.application.port.in.BindFileUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 兩段式檔案上傳逾時對帳排程配置類 (Configuration Layer)。
 * <p>
 * 僅當 {@code s3.reconciliation.enabled=true}（預設啟用，測試環境可關閉）時啟用 Spring 排程，
 * 定期透過 {@link BindFileUseCase#reconcileStaleInitializedFiles()} 修復卡死於
 * {@code INITIALIZED} 狀態的異常搬遷紀錄。
 */
@Slf4j
@Configuration
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name = "s3.reconciliation.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {

    private final BindFileUseCase bindFileUseCase;

    /**
     * 定期執行逾時 {@code INITIALIZED} 檔案對帳補償任務。
     */
    @Scheduled(fixedDelayString = "${s3.reconciliation.fixed-delay-ms:60000}")
    public void triggerStaleInitializedFileReconciliation() {
        int reconciled = bindFileUseCase.reconcileStaleInitializedFiles();
        if (reconciled > 0) {
            log.info("排程對帳任務已自動修復 {} 筆逾時搬遷檔案", reconciled);
        }
    }
}
