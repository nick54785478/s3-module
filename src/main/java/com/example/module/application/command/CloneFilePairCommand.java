package com.example.module.application.command;

/**
 * 單筆檔案複製配對命令 (Application Layer - Command)。
 * <p>
 * 用於描述批次複製作業中單一物件的來源 Key 與目標 Key 對應關係。
 *
 * @param sourceKey 來源物件鍵值（Object Key）
 * @param targetKey 目標物件鍵值（Object Key）
 */
public record CloneFilePairCommand(
                String sourceKey,
                String targetKey) {
}
