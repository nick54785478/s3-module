package com.example.module.application.command;

public record FileBoundCommand(
        String fileId,
        String tenantId) {
}
