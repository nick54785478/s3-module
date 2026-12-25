package com.example.module.application.command;

public record FileDeletedCommand(
        String fileId,
        String tenantId) {
}
