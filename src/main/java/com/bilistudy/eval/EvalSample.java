package com.bilistudy.eval;

/**
 * 离线评测单条标注样本（支持多课程扩展）。
 */
public record EvalSample(
        String id,
        String category,
        String bvid,
        String query,
        int expectedPart,
        double expectedStartSec,
        double expectedEndSec,
        boolean expectRefusal
) {
}
