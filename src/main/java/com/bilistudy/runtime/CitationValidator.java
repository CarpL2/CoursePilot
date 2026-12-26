package com.bilistudy.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性引用与时间戳校验器（Zero Hallucinated Timestamps 核心边界）。
 * 1. 校验模型回答中所有 [E#] 引用编号是否真实存在于本次 EvidenceBundle；
 * 2. 校验所有显式时间戳（如 [p1 01:30] / P1 01:30）是否落在真实证据区间内；
 * 3. 对越界/编造引用自动剔除并在结果中标记 valid=false。
 */
public final class CitationValidator {

    private static final double TIMESTAMP_TOLERANCE_SEC = 2.0;

    private static final Pattern EVIDENCE_REF_PATTERN = Pattern.compile("\\[E(\\d+)]", Pattern.CASE_INSENSITIVE);
    private static final Pattern PART_TIMESTAMP_PATTERN = Pattern.compile(
            "(?:\\[)?[pP](\\d+)\\s+(\\d{1,2}:\\d{2}(?::\\d{2})?)(?:])?"
    );

    public record ValidationResult(
            boolean valid,
            List<EvidenceItem> citedEvidences,
            List<String> invalidCitations,
            String sanitizedAnswer
    ) {
    }

    private CitationValidator() {
    }

    public static ValidationResult validate(String rawAnswer, EvidenceBundle bundle) {
        String answer = rawAnswer == null ? "" : rawAnswer;
        Map<String, EvidenceItem> evidenceMap = bundle != null ? bundle.byId() : Map.of();
        List<EvidenceItem> allItems = bundle != null && bundle.items() != null ? bundle.items() : List.of();

        Map<String, EvidenceItem> validCited = new LinkedHashMap<>();
        List<String> invalidCitations = new ArrayList<>();

        // 1. 校验 [E#] 引用编号
        Matcher refMatcher = EVIDENCE_REF_PATTERN.matcher(answer);
        StringBuilder sanitizedStep1 = new StringBuilder();
        while (refMatcher.find()) {
            String key = "E" + refMatcher.group(1);
            EvidenceItem found = evidenceMap.get(key);
            if (found != null) {
                validCited.putIfAbsent(key, found);
                refMatcher.appendReplacement(sanitizedStep1, Matcher.quoteReplacement("[" + key + "]"));
            } else {
                invalidCitations.add("[" + key + "]");
                refMatcher.appendReplacement(sanitizedStep1, "");
            }
        }
        refMatcher.appendTail(sanitizedStep1);
        String afterStep1 = sanitizedStep1.toString();

        // 2. 校验显式分 P 时间戳（如 [p1 01:30] 或 P1 01:30）
        Matcher tsMatcher = PART_TIMESTAMP_PATTERN.matcher(afterStep1);
        StringBuilder sanitizedStep2 = new StringBuilder();
        while (tsMatcher.find()) {
            int part = Integer.parseInt(tsMatcher.group(1));
            double sec = parseClockToSeconds(tsMatcher.group(2));
            boolean matched = false;
            for (EvidenceItem item : allItems) {
                if (item.partIndex() == part && item.containsSecond(sec, TIMESTAMP_TOLERANCE_SEC)) {
                    matched = true;
                    validCited.putIfAbsent(item.id().toUpperCase(), item);
                    break;
                }
            }
            if (matched) {
                tsMatcher.appendReplacement(sanitizedStep2, Matcher.quoteReplacement(tsMatcher.group(0)));
            } else {
                invalidCitations.add(tsMatcher.group(0));
                tsMatcher.appendReplacement(sanitizedStep2, "[已拦截未验证时间戳]");
            }
        }
        tsMatcher.appendTail(sanitizedStep2);

        String finalAnswer = sanitizedStep2.toString().replaceAll(" {2,}", " ").trim();
        boolean valid = invalidCitations.isEmpty();
        return new ValidationResult(
                valid,
                List.copyOf(validCited.values()),
                List.copyOf(invalidCitations),
                finalAnswer
        );
    }

    static double parseClockToSeconds(String clock) {
        String[] parts = clock.trim().split(":");
        if (parts.length == 2) {
            return Integer.parseInt(parts[0]) * 60.0 + Integer.parseInt(parts[1]);
        }
        if (parts.length == 3) {
            return Integer.parseInt(parts[0]) * 3600.0
                    + Integer.parseInt(parts[1]) * 60.0
                    + Integer.parseInt(parts[2]);
        }
        return -1.0;
    }
}
