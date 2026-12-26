package com.bilistudy.storage;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 面向 SQLite FTS5 的中英混合分词器与安全查询构造器。
 * - 英文/数字/技术缩写（如 vibe, coding, sdd, c++）转小写整词保留；
 * - 中文连续片段切分为单字 + 二元词组（bigram），兼顾召回率与短语精确度。
 */
public final class FtsTokenizer {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_+#.-]+|[\\u4e00-\\u9fff]+");

    public record FtsQuery(String expression, List<String> terms) {
        public boolean isEmpty() {
            return expression == null || expression.isEmpty();
        }
    }

    private FtsTokenizer() {
    }

    public static String tokenize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN_PATTERN.matcher(text);
        while (matcher.find()) {
            String seg = matcher.group();
            char first = seg.charAt(0);
            if (first >= '\u4e00' && first <= '\u9fff') {
                if (seg.length() == 1) {
                    tokens.add(seg);
                } else {
                    for (int i = 0; i < seg.length(); i++) {
                        tokens.add(String.valueOf(seg.charAt(i)));
                    }
                    for (int i = 0; i < seg.length() - 1; i++) {
                        tokens.add(seg.substring(i, i + 2));
                    }
                }
            } else {
                String cleaned = stripLeadingTrailingDotsHyphens(seg.toLowerCase(Locale.ROOT));
                if (!cleaned.isEmpty()) {
                    tokens.add(cleaned);
                }
            }
        }
        return String.join(" ", tokens);
    }

    public static FtsQuery buildFtsQuery(String query) {
        String tokenized = tokenize(query);
        if (tokenized.isEmpty()) {
            return new FtsQuery("", List.of());
        }
        String[] rawTokens = tokenized.split("\\s+");
        Set<String> dedup = new LinkedHashSet<>();
        for (String t : rawTokens) {
            if (!t.isEmpty()) {
                dedup.add(t);
            }
        }

        List<String> rich = new ArrayList<>();
        for (String t : dedup) {
            if (t.length() >= 2 || isAscii(t)) {
                rich.add(t);
            }
        }
        List<String> chosen = !rich.isEmpty() ? rich : new ArrayList<>(dedup);
        if (chosen.isEmpty()) {
            return new FtsQuery("", List.of());
        }

        List<String> escaped = new ArrayList<>(chosen.size());
        for (String term : chosen) {
            escaped.add("\"" + term.replace("\"", "\"\"") + "\"");
        }
        return new FtsQuery(String.join(" OR ", escaped), List.copyOf(chosen));
    }

    private static String stripLeadingTrailingDotsHyphens(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '.' || s.charAt(start) == '-')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == '-')) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) {
                return false;
            }
        }
        return true;
    }
}
