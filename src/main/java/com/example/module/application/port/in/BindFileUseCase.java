package com.example.module.application.port.in;

import com.example.module.application.command.BindFileCommand;
import com.example.module.application.command.GeneratePresignedUploadCommand;
import com.example.module.application.dto.FileGottenResult;
import com.example.module.application.dto.PresignedUrlGottenResult;

/**
 * 兩段式檔案上傳與正式綁定 Inbound Port (Application Layer - UseCase)。
 * <p>
 * 實作 Staging Bucket ＋ TCC 狀態機最終一致性流程：
 * <ol>
 *   <li>階段一：簽發僅限寫入暫存區（Temp Bucket）的預簽名上傳連結。</li>
 *   <li>階段二：於業務表單提交時，透過三段式短交易執行跨桶搬遷（Temp → Formal）並將狀態推進為 {@code ACTIVE}。</li>
 *   <li>階段三／四：透過冪等補償對帳修復因資料庫斷線或 Pod 崩潰而卡在 {@code INITIALIZED} 的異常紀錄。</li>
 * </ol>
 */
public interface BindFileUseCase {

    /**
     * 簽發兩段式上傳第一階段專用之暫存區預簽名上傳網址（強制指向 {@code s3.temp-bucket}）。
     *
     * @param command 預簽名上傳請求命令（其中 {@code bucket} 欄位將被忽略，統一導向暫存區 Bucket）
     * @return 包含 {@code fileId}、暫存 Bucket、結構化物件鍵值與限時 PUT URL 的結果 DTO
     */
    PresignedUrlGottenResult generateStagingPresignedUploadUrl(GeneratePresignedUploadCommand command);

    /**
     * 執行兩段式上傳第二階段：驗證暫存檔歸屬與存在性，將物件由暫存區跨桶搬遷至正式區並啟用中繼資料。
     * <p>
     * 支援冪等呼叫（已成功綁定於相同正式區時直接回傳既有結果）與失敗後重試（允許由 {@code FAILED} 重新進入搬遷）。
     *
     * @param command 檔案綁定命令
     * @return 完成搬遷並轉為 {@code ACTIVE} 狀態的檔案中繼資料 DTO
     */
    FileGottenResult bindFile(BindFileCommand command);

    /**
     * 掃描並冪等補償長時間停留在 {@code INITIALIZED} 狀態的異常搬遷紀錄（Scenario C 對帳修復）。
     *
     * @return 本次對帳完成狀態修復（轉為 {@code ACTIVE} 或 {@code FAILED}）的紀錄筆數
     */
    int reconcileStaleInitializedFiles();
}
