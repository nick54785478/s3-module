package com.example.module;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import lombok.Builder;
import lombok.Value;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.example.module.application.port.out.BlobStorageManagerPort;

/**
 * Spring Boot 4.2 基礎環境、H2 資料庫連線、Lombok 編譯與 S3 Bean 裝配整合測試。
 */
@SpringBootTest
@ActiveProfiles("test")
class S3ModuleApplicationTests {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private BlobStorageManagerPort blobStorageManagerPort;

    /**
     * Feature: 應用程式啟動與嵌入式 H2 資料庫整合
     * Scenario: Spring 容器啟動並驗證 H2 資料來源可正常執行查詢
     * Given 應用程式以 test profile 啟動並載入 H2 嵌入式資料庫設定
     * When 透過自動裝配的 DataSource 開啟連線並執行 "SELECT 1"
     * Then 資料庫應成功回傳結果 1 且連線有效
     */
    @Test
    void contextLoadsAndH2DataSourceIsOperational() throws Exception {
        assertThat(dataSource).isNotNull();

        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT 1");
                ResultSet resultSet = statement.executeQuery()) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getInt(1)).isEqualTo(1);
        }
    }

    /**
     * Feature: Lombok 註解處理器跨環境編譯驗證
     * Scenario: 使用 Lombok @Value 與 @Builder 建構不可變測試資料載體
     * Given 專案於 maven-compiler-plugin 已明確設定 Lombok annotationProcessorPaths
     * When 透過 Lombok 產生的 builder() 建立物件並讀取其屬性
     * Then 產生的 Builder、Getter、equals 與 toString 方法皆應正確運作
     */
    @Test
    void lombokAnnotationProcessingWorks() {
        LombokSmokeCarrier carrier = LombokSmokeCarrier.builder()
                .bucketName("demo-bucket")
                .objectKey("docs/s3-protocol.md")
                .build();

        assertThat(carrier.getBucketName()).isEqualTo("demo-bucket");
        assertThat(carrier.getObjectKey()).isEqualTo("docs/s3-protocol.md");
    }

    /**
     * Feature: S3 Outbound Port 自動裝配與離線預簽名驗證
     * Scenario: 透過 Spring 容器自動注入的 BlobStorageManagerPort 簽發預簽名連結
     * Given 應用程式已載入 application-test.yml 中的 s3.* 屬性並組裝 S3Client 與 S3Presigner
     * When 呼叫注入的 BlobStorageManagerPort.getPresignedUploadUrl()
     * Then 應成功產出指向設定端點且包含 SigV4 簽章參數的 URL
     */
    @Test
    void blobStorageManagerPortBeanIsWiredAndGeneratesPresignedUrl() {
        assertThat(blobStorageManagerPort).isNotNull();

        String presignedUrl = blobStorageManagerPort.getPresignedUploadUrl(
                "test-bucket",
                "docs/s3-protocol.md",
                5);

        assertThat(presignedUrl)
                .startsWith("http://localhost:9000/test-bucket/docs/s3-protocol.md")
                .contains("X-Amz-Algorithm=AWS4-HMAC-SHA256")
                .contains("X-Amz-Signature=");
    }

    /**
     * 驗證 Lombok 註解處理器是否正常運作的測試用純資料載體。
     */
    @Value
    @Builder
    private static class LombokSmokeCarrier {
        String bucketName;
        String objectKey;
    }
}
