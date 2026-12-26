package com.bilistudy.model;

/**
 * 考点与视频时间片的对齐记录。
 * verdict: must_watch | optional | not_covered
 */
public record AlignmentRecord(
        Long id,
        long syllabusItemId,
        Long chunkId,
        double relevance,
        String verdict,
        String reason
) {
    public static final String VERDICT_MUST_WATCH = "must_watch";
    public static final String VERDICT_OPTIONAL = "optional";
    public static final String VERDICT_NOT_COVERED = "not_covered";
}
