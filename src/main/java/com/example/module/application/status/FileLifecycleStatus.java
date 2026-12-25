package com.example.module.application.status;

import java.util.EnumSet;
import java.util.Set;

/**
 * 檔案中繼資料生命週期狀態列舉 (Application Layer)。
 * <p>
 * 統一控管單桶預簽名確認、分段上傳以及兩段式檔案上傳（Staging Bucket → Formal Bucket）
 * 之標準狀態與合法狀態轉換規則，避免業務服務以鬆散字串比對導致狀態不一致。
 * <ul>
 *   <li>{@link #PENDING_UPLOAD}：已分配 {@code fileId} 與 S3 物件路徑，等待客戶端直傳至儲存體（或暫存區）。</li>
 *   <li>{@link #INITIALIZED}：兩段式綁定已進入搬遷中狀態（TCC Try），等待跨 Bucket 複製並晉升至正式區。</li>
 *   <li>{@link #ACTIVE}：檔案已確認存在於正式區，為對外業務查詢與下載之唯一有效狀態。</li>
 *   <li>{@link #FAILED}：兩段式跨 Bucket 搬遷失敗，暫存檔保留於 Temp Bucket 供排查或重試。</li>
 *   <li>{@link #ABORTED}：分段上傳或上傳流程已中止，S3 端無有效實體物件。</li>
 * </ul>
 */
public enum FileLifecycleStatus {

    /**
     * 已分配檔案識別碼與路徑，等待客戶端透過預簽名 URL 或分段上傳寫入實體檔案。
     */
    PENDING_UPLOAD,

    /**
     * 兩段式綁定已初始化（TCC Try 階段），系統正在將暫存區檔案搬遷至正式區。
     */
    INITIALIZED,

    /**
     * 實體檔案已確認存在於正式區（Completed / Active），可供業務系統查詢、下載與複製。
     */
    ACTIVE,

    /**
     * 兩段式跨 Bucket 搬遷失敗，保留暫存檔於 Temp Bucket 供後續重試或由 Lifecycle Policy 清理。
     */
    FAILED,

    /**
     * 對應分段上傳已中止，S3 端無有效實體物件。
     */
    ABORTED;

    /**
     * 檢核目前狀態是否允許轉換至目標狀態。
     *
     * @param target 目標生命週期狀態
     * @return 若為合法轉換回傳 {@code true}，否則回傳 {@code false}
     */
    public boolean canTransitionTo(FileLifecycleStatus target) {
        if (target == null) {
            return false;
        }
        return allowedTargets().contains(target);
    }

    /**
     * 依據字串值解析為對應的 {@link FileLifecycleStatus}。
     *
     * @param value 狀態字串值
     * @return 對應之狀態列舉
     * @throws IllegalArgumentException 當字串為空或非合法狀態值時拋出
     */
    public static FileLifecycleStatus fromValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("檔案狀態不可為空");
        }
        try {
            return FileLifecycleStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支援的檔案生命週期狀態: " + value, e);
        }
    }

    private Set<FileLifecycleStatus> allowedTargets() {
        return switch (this) {
            case PENDING_UPLOAD -> EnumSet.of(INITIALIZED, ACTIVE, ABORTED);
            case INITIALIZED -> EnumSet.of(ACTIVE, FAILED);
            case FAILED -> EnumSet.of(INITIALIZED, ABORTED);
            case ACTIVE, ABORTED -> EnumSet.noneOf(FileLifecycleStatus.class);
        };
    }
}
