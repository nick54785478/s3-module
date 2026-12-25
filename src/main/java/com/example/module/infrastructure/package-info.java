/**
 * 基礎設施層（Infrastructure Layer - Outbound Adapters）。
 * <p>
 * 負責實作應用層宣告的 Outbound Ports，並封裝所有外部技術細節：
 * <ul>
 * <li>{@code persistence/}：依 Aggregate 分類的持久化實體（以 {@code Entity} 結尾）與 Spring
 * Data Repository。</li>
 * <li>{@code messaging/}：訊息佇列 Broker 介接模組。</li>
 * <li>{@code adapter/}：實作 {@code application.port.out} 介面的 Outbound Adapters（以
 * {@code Adapter} 結尾）。</li>
 * </ul>
 */
package com.example.module.infrastructure;
