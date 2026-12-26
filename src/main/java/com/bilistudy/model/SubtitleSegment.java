package com.bilistudy.model;

/**
 * 单条带时间戳的原始字幕或本地 ASR 转写片段。
 */
public record SubtitleSegment(
        double startSec,
        double endSec,
        String text
) {
}
