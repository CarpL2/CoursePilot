package com.bilistudy.model;

import java.util.Map;

/**
 * 单分 P 字幕入库统计结果。
 */
public record IngestResult(
        long courseId,
        long videoId,
        String bvid,
        int partIndex,
        int rawSegmentCount,
        int parentCount,
        int childCount,
        Map<String, Integer> polishReplacements
) {
}
