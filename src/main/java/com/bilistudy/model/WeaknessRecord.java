package com.bilistudy.model;

/**
 * 薄弱点长期记忆记录（绑定精确视频证据片段与跳转秒数，支持修订状态 active -> resolved）。
 */
public record WeaknessRecord(
        long id,
        long courseId,
        String topic,
        String question,
        String userAnswer,
        String expectedPoints,
        String status,
        int wrongCount,
        Long evidenceChunkId,
        String jumpUrl,
        String updatedAt
) {
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_RESOLVED = "resolved";
}
