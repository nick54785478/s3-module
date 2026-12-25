package com.example.module.infrastructure.adapter.s3;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;

import com.example.module.application.port.out.ObjectKeyGeneratorPort;
import com.example.module.infrastructure.helper.ObjectKeyHelper;

/**
 * S3 物件鍵值產生器適配器 (Infrastructure Layer - Outbound Adapter)。
 * <p>
 * 委派 {@link ObjectKeyHelper} 執行路徑推導與路徑穿越消毒，避免應用層直接依賴基礎設施工具類。
 */
@Component
class ObjectKeyGeneratorAdapter implements ObjectKeyGeneratorPort {

    @Override
    public String generateKey(String tenantId, String fileId, String originalFileName, LocalDateTime createdAt) {
        return ObjectKeyHelper.generateKey(tenantId, fileId, originalFileName, createdAt);
    }
}
