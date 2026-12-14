package com.inksight.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "inksight")
public record AppProperties(String storagePath, String privateDataPath, String corsOrigins, String cardImagePath, Ai ai) {
    public record Ai(String provider, String apiKey, String ocrProvider, String ocrModel) {}
}
