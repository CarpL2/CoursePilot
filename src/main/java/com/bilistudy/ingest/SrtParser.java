package com.bilistudy.ingest;

import com.bilistudy.model.SubtitleSegment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析标准 .srt 字幕文件与本地 faster-whisper .json 转写输出。
 */
public final class SrtParser {

    private static final Pattern SRT_TIME_PATTERN = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})"
    );
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private SrtParser() {
    }

    public static List<SubtitleSegment> parseSrtText(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String normalized = content.startsWith("\uFEFF") ? content.substring(1) : content;
        String[] blocks = normalized.trim().split("\\r?\\n\\s*\\r?\\n");
        List<SubtitleSegment> segments = new ArrayList<>();

        for (String block : blocks) {
            String[] rawLines = block.split("\\r?\\n");
            List<String> lines = new ArrayList<>();
            for (String line : rawLines) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    lines.add(trimmed);
                }
            }
            if (lines.isEmpty()) {
                continue;
            }

            int timeLineIdx = -1;
            Matcher matched = null;
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = SRT_TIME_PATTERN.matcher(lines.get(i));
                if (m.find()) {
                    timeLineIdx = i;
                    matched = m;
                    break;
                }
            }
            if (matched == null) {
                continue;
            }

            double startSec = toSeconds(matched.group(1), matched.group(2), matched.group(3), matched.group(4));
            double endSec = toSeconds(matched.group(5), matched.group(6), matched.group(7), matched.group(8));

            StringBuilder sb = new StringBuilder();
            for (int i = timeLineIdx + 1; i < lines.size(); i++) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(lines.get(i));
            }
            String text = sb.toString().trim();
            if (!text.isEmpty()) {
                segments.add(new SubtitleSegment(startSec, endSec, text));
            }
        }
        return segments;
    }

    public static List<SubtitleSegment> parseSrtFile(Path path) throws IOException {
        String content = Files.readString(path, StandardCharsets.UTF_8);
        return parseSrtText(content);
    }

    public static List<SubtitleSegment> parseWhisperJson(Path path) throws IOException {
        JsonNode root = OBJECT_MAPPER.readTree(path.toFile());
        JsonNode arr = root.path("segments");
        if (!arr.isArray()) {
            return List.of();
        }
        List<SubtitleSegment> segments = new ArrayList<>();
        for (JsonNode item : arr) {
            String text = item.path("text").asText("").trim();
            if (!text.isEmpty()) {
                double startSec = round3(item.path("start").asDouble(0.0));
                double endSec = round3(item.path("end").asDouble(0.0));
                segments.add(new SubtitleSegment(startSec, endSec, text));
            }
        }
        return segments;
    }

    private static double toSeconds(String h, String m, String s, String ms) {
        String paddedMs = (ms + "000").substring(0, 3);
        double total = Integer.parseInt(h) * 3600.0
                + Integer.parseInt(m) * 60.0
                + Integer.parseInt(s)
                + Integer.parseInt(paddedMs) / 1000.0;
        return round3(total);
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
