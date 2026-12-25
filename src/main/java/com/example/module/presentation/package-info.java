/**
 * 表現層（Presentation Layer - Inbound Adapters）。
 * <p>
 * 負責處理外部協定（如 REST API / S3 HTTP API）請求與回應：
 * <ul>
 * <li>{@code resource/in/}：純請求資料載體（{@code V + N + Resource}）。</li>
 * <li>{@code resource/out/}：純回應資料載體（{@code N + Ved + Resource}）。</li>
 * <li>{@code assembler/}：負責 Resource 與 Command / Query / Result 之間的防腐層轉換。</li>
 * </ul>
 */
package com.example.module.presentation;
