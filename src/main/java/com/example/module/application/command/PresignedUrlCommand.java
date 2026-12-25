package com.example.module.application.command;

import java.util.Map;

public record PresignedUrlCommand(
        String tenantId,
        String type,
        String originalFileName,
        String mimeType,
        Long size,
        String checksum,
        Map<String, String> tags,
        int expiryMinutes) {
}
