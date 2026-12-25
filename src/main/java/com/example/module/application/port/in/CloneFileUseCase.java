package com.example.module.application.port.in;

import com.example.module.application.command.CloneFileCommand;
import com.example.module.application.dto.FileGottenResult;

/**
 * 複製檔案 Inbound Port (Application Layer - UseCase)。
 */
public interface CloneFileUseCase {

    /**
     * 依來源檔案識別碼於 S3 伺服器端複製出新檔案並建立新的中繼資料紀錄。
     *
     * @param command 複製檔案命令
     * @return 複製產出的新檔案中繼資料結果
     */
    FileGottenResult cloneFile(CloneFileCommand command);
}
