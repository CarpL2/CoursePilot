package com.bilistudy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "bilistudy")
public record StudyProperties(
        String dbPath,
        double childWindowSec,
        double parentWindowSec,
        String defaultGlossaryPath
) {
    public StudyProperties {
        if (dbPath == null || dbPath.isBlank()) {
            dbPath = "data/bilistudy.db";
        }
        if (childWindowSec <= 0) {
            childWindowSec = 45.0;
        }
        if (parentWindowSec <= 0) {
            parentWindowSec = 300.0;
        }
    }
}
