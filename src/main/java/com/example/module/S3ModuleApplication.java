package com.example.module;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * S3 模組應用程式入口點。
 * <p>
 * 負責啟動 Spring Boot 4.2 應用程式容器，並掃描組裝系統內各分層（Presentation、Application、
 * Infrastructure 與 Config）的元件。
 */
@SpringBootApplication
public class S3ModuleApplication {

    /**
     * 應用程式主進入點。
     *
     * @param args 命令列啟動參數
     */
    public static void main(String[] args) {
        SpringApplication.run(S3ModuleApplication.class, args);
    }
}
