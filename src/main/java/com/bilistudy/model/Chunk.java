package com.bilistudy.model;

/**
 * 父子时间片单元。
 * 原则：rawText 与 polishedText 分离存储，原始事实永不覆写。
 */
public record Chunk(
        String role,
        double startSec,
        double endSec,
        String rawText,
        String polishedText,
        Integer parentIndex,
        Long chunkId,
        Long parentId
) {
    public static final String ROLE_PARENT = "parent";
    public static final String ROLE_CHILD = "child";

    public static Chunk parent(double startSec, double endSec, String rawText, String polishedText) {
        return new Chunk(ROLE_PARENT, startSec, endSec, rawText, polishedText, null, null, null);
    }

    public static Chunk child(double startSec, double endSec, String rawText, String polishedText, int parentIndex) {
        return new Chunk(ROLE_CHILD, startSec, endSec, rawText, polishedText, parentIndex, null, null);
    }
}
