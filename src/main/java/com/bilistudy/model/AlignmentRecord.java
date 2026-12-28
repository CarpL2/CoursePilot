package com.bilistudy.model;

/**
 * 考点与视频时间片的对齐记录。
 * verdict: must_watch | optional | not_covered
 * segmentRole: concept（概念讲解） | example（例题/真题演练）
 */
public record AlignmentRecord(
        Long id,
        long syllabusItemId,
        Long chunkId,
        double relevance,
        String verdict,
        String reason,
        String segmentRole
) {
    public static final String VERDICT_MUST_WATCH = "must_watch";
    public static final String VERDICT_OPTIONAL = "optional";
    public static final String VERDICT_NOT_COVERED = "not_covered";

    public static final String ROLE_CONCEPT = "concept";
    public static final String ROLE_EXAMPLE = "example";

    public AlignmentRecord {
        if (segmentRole == null || segmentRole.isBlank()) {
            segmentRole = ROLE_CONCEPT;
        }
    }

    public AlignmentRecord(
            Long id,
            long syllabusItemId,
            Long chunkId,
            double relevance,
            String verdict,
            String reason
    ) {
        this(id, syllabusItemId, chunkId, relevance, verdict, reason, ROLE_CONCEPT);
    }
}
