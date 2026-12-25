package com.example.module.config.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * S3 協議物件儲存配置屬性 (Configuration Layer)。
 * <p>
 * 對應設定檔前綴 {@code s3.*}，透過可外部化參數相容多數 S3 協議實作
 * （如 AWS S3、MinIO、RustFS、Cloudflare R2、Ceph RGW、阿里雲 OSS 等）。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "s3")
public class S3Properties {

    /**
     * S3 服務連線端點（例如 {@code http://localhost:9000}）。
     * 若留空則由 AWS SDK 依 {@code region} 使用預設 AWS S3 端點。
     */
    private String endpoint;

    /**
     * 供外部瀏覽器或前端直傳／下載使用的公開端點（選填）。
     * <p>
     * 在 Docker / Kubernetes 內網環境下，後端呼叫端點（如 {@code http://rustfs:9000}）
     * 與前端可存取端點（如 {@code https://s3.example.com}）不同時，{@code S3Presigner}
     * 會優先使用此端點進行 SigV4 簽章；若未設定則自動回退至 {@link #endpoint}。
     */
    private String publicEndpoint;

    /**
     * 區域識別碼（自架 MinIO / RustFS 通常為 {@code us-east-1}，Cloudflare R2 為 {@code auto}）。
     */
    private String region = "us-east-1";

    /**
     * S3 存取金鑰識別碼（Access Key ID）。
     */
    private String accessKey = "";

    /**
     * S3 存取私密金鑰（Secret Access Key）。
     */
    private String secretKey = "";

    /**
     * 是否強制使用 Path-Style 位址風格（{@code endpoint/bucket/key}）。
     * <ul>
     * <li>MinIO、RustFS、Ceph、內網自架環境建議設為 {@code true}。</li>
     * <li>AWS S3、阿里雲 OSS、騰訊雲 COS 等虛擬主機風格環境建議設為 {@code false}。</li>
     * </ul>
     */
    private boolean pathStyleAccess = true;

    /**
     * 是否將 AWS SDK v2 校驗和模式限定為 {@code WHEN_REQUIRED}。
     * <p>
     * 啟用此選項可避免 AWS SDK v2.30+ 預設附加額外 Flexible Checksum 標頭，
     * 防止與 RustFS、MinIO、Cloudflare R2 等第三方 S3 實作產生相容性錯誤。
     */
    private boolean checksumWhenRequired = true;

    /**
     * 取得供 {@code S3Presigner} 簽章使用的有效端點（優先回傳 {@code publicEndpoint}）。
     *
     * @return 有效簽章端點字串；若兩者皆未設定則回傳 null
     */
    public String resolvePresignerEndpoint() {
        if (publicEndpoint != null && !publicEndpoint.isBlank()) {
            return publicEndpoint.trim();
        }
        if (endpoint != null && !endpoint.isBlank()) {
            return endpoint.trim();
        }
        return null;
    }
}
