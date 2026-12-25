/**
 * 應用層（Application Layer）。
 * <p>
 * 負責業務流程調度與 CQRS 編排，統一收容：
 * <ul>
 * <li>{@code port/in/}：對外開放的 Inbound Ports（UseCase 介面）。</li>
 * <li>{@code port/out/}：對基礎設施層宣告的 Outbound Ports（Repository / External Service
 * Port 介面）。</li>
 * <li>{@code service/}：實作 Inbound Port 的 ApplicationService / CommandService /
 * QueryService。</li>
 * <li>{@code dto/} 與 {@code assembler/}：純資料載體 DTO / View 與專屬轉換器 Assembler。</li>
 * </ul>
 */
package com.example.module.application;
