package com.bilistudy.model;

/**
 * 从考纲/PPT 导入的结构化考点条目（保留原始来源文件与页码/章节）。
 */
public record SyllabusItem(
        Long id,
        long courseId,
        String sourceFile,
        String pageRef,
        String topic,
        String detail
) {
    public static SyllabusItem of(String sourceFile, String pageRef, String topic, String detail) {
        return new SyllabusItem(null, 0L, sourceFile, pageRef, topic, detail);
    }
}
