package com.example.module.config.config;

import java.net.URI;

import com.example.module.config.properties.S3Properties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * AWS SDK v2 S3 客戶端組裝配置 (Configuration Layer)。
 * <p>
 * 集中負責建立通用 S3 協議的 {@link S3Client} 與 {@link S3Presigner} Bean，
 * 並依據 {@link S3Properties} 套用 Path-Style、Endpoint Override 與跨廠商 Checksum 相容策略。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(S3Properties.class)
public class S3ClientConfig {

    /**
     * 建立共用 {@link S3Client} Bean，供基礎設施層 Adapter 執行同步物件儲存操作。
     *
     * @param properties S3 協議連線與相容性設定
     * @return 已組態完成的 {@link S3Client} 實例
     */
    @Bean(destroyMethod = "close")
    public S3Client s3Client(S3Properties properties) {
        log.info("Initializing S3Client: endpoint={}, region={}, accessKey={}, pathStyleAccess={}, checksumWhenRequired={}",
                properties.getEndpoint(),
                properties.getRegion(),
                properties.getAccessKey(),
                properties.isPathStyleAccess(),
                properties.isChecksumWhenRequired());
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.getRegion()))
                .credentialsProvider(buildCredentialsProvider(properties))
                .forcePathStyle(properties.isPathStyleAccess());

        if (properties.getEndpoint() != null && !properties.getEndpoint().isBlank()) {
            builder.endpointOverride(URI.create(properties.getEndpoint().trim()));
        }

        if (properties.isChecksumWhenRequired()) {
            builder.requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        }

        return builder.build();
    }

    /**
     * 建立共用 {@link S3Presigner} Bean，供基礎設施層 Adapter 簽發單檔與分段預簽名 URL。
     *
     * @param properties S3 協議連線與公開端點設定
     * @return 已組態完成的 {@link S3Presigner} 實例
     */
    @Bean(destroyMethod = "close")
    public S3Presigner s3Presigner(S3Properties properties) {
        S3Presigner.Builder builder = S3Presigner.builder()
                .region(Region.of(properties.getRegion()))
                .credentialsProvider(buildCredentialsProvider(properties))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(properties.isPathStyleAccess())
                        .build());

        String presignerEndpoint = properties.resolvePresignerEndpoint();
        if (presignerEndpoint != null) {
            builder.endpointOverride(URI.create(presignerEndpoint));
        }

        return builder.build();
    }

    /**
     * 依設定建構憑證提供者：若有明確設定 AccessKey / SecretKey 則使用靜態憑證，
     * 否則回退至 AWS 預設憑證鏈（環境變數、IAM Role 等）。
     *
     * @param properties S3 設定屬性
     * @return {@link AwsCredentialsProvider} 實例
     */
    private AwsCredentialsProvider buildCredentialsProvider(S3Properties properties) {
        boolean hasAccessKey = properties.getAccessKey() != null && !properties.getAccessKey().isBlank();
        boolean hasSecretKey = properties.getSecretKey() != null && !properties.getSecretKey().isBlank();
        if (hasAccessKey && hasSecretKey) {
            return StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.getAccessKey(), properties.getSecretKey()));
        }
        return DefaultCredentialsProvider.builder().build();
    }
}
