/**
 * 配置層（Configuration Layer - The Dirtiest Layer）。
 * <p>
 * 集中存放所有與框架或基礎設施高度耦合的 Spring {@code @Configuration}、Bean 組裝與外部化屬性繫結，
 * 避免技術配置散落於應用層與其他業務分層：
 * <ul>
 *   <li>{@code config/}：Spring 配置類與核心基礎設施 Bean 註冊：
 *     <ul>
 *       <li>{@code S3ClientConfig}：組裝 AWS SDK v2 {@code S3Client} 與 {@code S3Presigner}（支援 Path-Style、公開簽章端點與跨廠商 Checksum 相容策略）。</li>
 *       <li>{@code AsyncExecutorConfig}：啟用 {@code @EnableAsync} 並註冊 S3 非同步批次作業專用執行緒池 {@code s3AsyncExecutor}。</li>
 *       <li>{@code SchedulingConfig}：依 {@code s3.reconciliation.enabled} 啟用排程，定期觸發兩段式上傳逾時 {@code INITIALIZED} 對帳補償任務。</li>
 *       <li>{@code OpenApiConfig}：配置 OpenAPI 3 與 Swagger UI 全域 API 文件元資訊。</li>
 *     </ul>
 *   </li>
 *   <li>{@code properties/}：外部化設定屬性繫結物件（{@code @ConfigurationProperties}）：
 *     <ul>
 *       <li>{@code S3Properties}：繫結 {@code s3.*} 設定（搭配 {@code application-rustfs.yml}、{@code application-minio.yml} 等 Profile 切換底層 S3 儲存後端）。</li>
 *     </ul>
 *   </li>
 * </ul>
 */
package com.example.module.config;
