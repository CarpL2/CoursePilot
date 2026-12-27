package com.bilistudy.agent;

import java.util.List;

/**
 * 上下文规划结果与全链路可观测性指标。
 */
public record ContextPlan(
        Intent intent,
        int topK,
        int maxContextChars,
        boolean includeSyllabus,
        boolean includeWeaknesses,
        String rewrittenQuery,
        boolean fallbackUsed,
        List<String> corrections
) {
    public enum Intent {
        CONCEPT_LOCATE,
        CROSS_PART_COMPARE,
        SYLLABUS_CHECK,
        WEAKNESS_REVIEW
    }

    public record ContextPipelineMetrics(
            String intent,
            boolean planFallback,
            List<String> planCorrections,
            int retrievedCandidates,
            int assembledEvidences,
            boolean budgetTruncated,
            int syllabusInjected,
            int weaknessesInjected
    ) {
    }
}
