package com.example.module.presentation.advice;

import java.time.LocalDateTime;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.example.module.application.exception.FileNotFoundException;
import com.example.module.application.exception.FileStorageException;
import com.example.module.presentation.resource.out.ErrorOccurredResource;

/**
 * 全域 REST 例外處理器 (Presentation Layer)。
 * <p>
 * 統一攔截應用層與參數驗證例外，並轉換為一致的 {@link ErrorOccurredResource} HTTP 回應格式。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 處理找不到檔案或分段上傳工作階段的例外（HTTP 404）。
     *
     * @param ex 找不到檔案例外
     * @return 標準錯誤回應載體
     */
    @ExceptionHandler(FileNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorOccurredResource handleFileNotFound(FileNotFoundException ex) {
        return new ErrorOccurredResource("FILE_NOT_FOUND", ex.getMessage(), LocalDateTime.now());
    }

    /**
     * 處理請求 Body 欄位校驗失敗例外（HTTP 400）。
     *
     * @param ex Jakarta Validation 校驗例外
     * @return 標準錯誤回應載體
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorOccurredResource handleValidationFailure(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return new ErrorOccurredResource("INVALID_REQUEST", message, LocalDateTime.now());
    }

    /**
     * 處理缺少必填請求參數或不合法參數值例外（HTTP 400）。
     *
     * @param ex 缺少查詢參數或參數驗證例外
     * @return 標準錯誤回應載體
     */
    @ExceptionHandler({ MissingServletRequestParameterException.class, IllegalArgumentException.class })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorOccurredResource handleBadRequest(Exception ex) {
        return new ErrorOccurredResource("INVALID_REQUEST", ex.getMessage(), LocalDateTime.now());
    }

    /**
     * 處理底層 S3 儲存體操作失敗例外（HTTP 502）。
     *
     * @param ex 檔案儲存例外
     * @return 標準錯誤回應載體
     */
    @ExceptionHandler(FileStorageException.class)
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    public ErrorOccurredResource handleFileStorageException(FileStorageException ex) {
        log.error("物件儲存操作異常: {}", ex.getMessage(), ex);
        return new ErrorOccurredResource("STORAGE_ERROR", ex.getMessage(), LocalDateTime.now());
    }
}
