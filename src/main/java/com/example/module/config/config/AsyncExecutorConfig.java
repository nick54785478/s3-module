package com.example.module.config.config;

import java.util.concurrent.Executor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 非同步任務執行緒池配置 (Configuration Layer)。
 * <p>
 * 啟用 Spring {@link EnableAsync} 並提供 S3 批次非同步操作（如批次複製、刪除）專用的執行緒池，
 * 避免佔用預設共享執行緒池而影響其他請求處理。
 */
@Configuration
@EnableAsync
public class AsyncExecutorConfig {

    /**
     * S3 非同步作業專用執行緒池 Bean 名稱。
     */
    public static final String S3_ASYNC_EXECUTOR = "s3AsyncExecutor";

    /**
     * 建立 S3 非同步批次作業專用 {@link ThreadPoolTaskExecutor}。
     *
     * @return 設定完成並已初始化的執行緒池
     */
    @Bean(name = S3_ASYNC_EXECUTOR)
    public Executor s3AsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("s3-async-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
