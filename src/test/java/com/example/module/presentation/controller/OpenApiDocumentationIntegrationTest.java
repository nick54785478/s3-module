package com.example.module.presentation.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SpringDoc OpenAPI 3 文件端點整合測試。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenApiDocumentationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    /**
     * Feature: OpenAPI 3 規格文件自動產生
     * Scenario: 呼叫 /v3/api-docs 取得完整 OpenAPI JSON 規格
     * Given 應用程式已引入 springdoc-openapi-starter-webmvc-ui 並配置 OpenApiConfig 與控制器註解
     * When 發送 GET /v3/api-docs 請求
     * Then 應回傳 HTTP 200 且包含自訂 API 標題、版本以及物件儲存與分段上傳端點定義
     */
    @Test
    void openApiDocsEndpointReturnsExpectedSpecification() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title").value("S3 Object Storage Module API"))
                .andExpect(jsonPath("$.info.version").value("v1"))
                .andExpect(jsonPath("$.paths['/api/v1/files']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/files/default']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/multipart-uploads']").exists());
    }
}
