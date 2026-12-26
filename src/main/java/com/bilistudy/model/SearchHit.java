package com.bilistudy.model;

import java.util.List;

/**
 * 单条检索命中结果（含 Small-to-Big 父章节上下文与精确到秒的 B 站跳转链接）。
 */
public record SearchHit(
        long chunkId,
        String bvid,
        String courseTitle,
        int partIndex,
        String videoTitle,
        double startSec,
        double endSec,
        double score,
        String childText,
        String childRawText,
        String parentText,
        String jumpUrl,
        List<String> matchedTerms
) {
    public static String buildBilibiliJumpUrl(String bvid, int partIndex, double startSec) {
        long sec = Math.max(0L, (long) Math.floor(startSec));
        return "https://www.bilibili.com/video/" + bvid + "?p=" + partIndex + "&t=" + sec;
    }
}
