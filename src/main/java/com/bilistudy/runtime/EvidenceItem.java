package com.bilistudy.runtime;

/**
 * 单条可引用的视频证据单元，绑定唯一编号（如 E1）与精确时间区间。
 */
public record EvidenceItem(
        String id,
        long chunkId,
        String bvid,
        int partIndex,
        String videoTitle,
        double startSec,
        double endSec,
        String childText,
        String parentContext,
        String jumpUrl
) {
    public String formatRange() {
        return "P" + partIndex + " " + formatClock(startSec) + "-" + formatClock(endSec);
    }

    public boolean containsSecond(double sec, double toleranceSec) {
        return sec >= (startSec - toleranceSec) && sec <= (endSec + toleranceSec);
    }

    public static String formatClock(double seconds) {
        long total = Math.max(0L, Math.round(seconds));
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) {
            return String.format("%02d:%02d:%02d", h, m, s);
        }
        return String.format("%02d:%02d", m, s);
    }
}
