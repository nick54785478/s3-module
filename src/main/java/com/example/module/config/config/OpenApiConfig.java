package com.example.module.config.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 / Swagger UI 全域配置 (Configuration Layer)。
 * <p>
 * 定義 S3 模組微服務的 OpenAPI 文件元資訊，供 Swagger UI（{@code /swagger-ui.html}）
 * 與標準規格端點（{@code /v3/api-docs}）展示使用。
 */
@Configuration
public class OpenApiConfig {

        /**
         * 建立自訂 {@link OpenAPI} 文件元資訊 Bean。
         *
         * @return 包含專案標題、版本與描述的 {@link OpenAPI} 設定
         */
        @Bean
        public OpenAPI s3ModuleOpenAPI() {
                return new OpenAPI()
                                .info(new Info()
                                                .title("S3 Object Storage Module API")
                                                .version("v1")
                                                .description("通用 S3 協議物件儲存功能型微服務 API，支援 AWS S3、MinIO、RustFS、Cloudflare R2 與 Ceph RGW，"
                                                                + "涵蓋單檔存取、預簽名直傳／預覽與大檔案分段上傳。")
                                                .contact(new Contact().name("S3 Module Team"))
                                                .license(new License().name("Apache 2.0")
                                                                .url("https://www.apache.org/licenses/LICENSE-2.0")));
        }
}
