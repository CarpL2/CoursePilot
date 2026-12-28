package com.bilistudy.ingest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于确定性术语表的字幕/转写纠偏模块。
 * 原则：永远不修改 rawText，仅生成可追溯、可重算的 polishedText。
 */
public final class TerminologyPolisher {

    private static final Pattern ASCII_WORD_PATTERN = Pattern.compile("[A-Za-z0-9 _.-]+");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final List<CompiledRule> rules;

    public record PolishResult(String polishedText, Map<String, Integer> replacements) {
    }

    private record CompiledRule(Pattern pattern, String canonical) {
    }

    private record AliasEntry(String alias, String canonical) {
    }

    public TerminologyPolisher(Map<String, List<String>> aliasesMap) {
        List<AliasEntry> entries = new ArrayList<>();
        if (aliasesMap != null) {
            for (Map.Entry<String, List<String>> entry : aliasesMap.entrySet()) {
                String canonical = entry.getKey();
                List<String> aliases = entry.getValue();
                if (canonical == null || aliases == null) {
                    continue;
                }
                for (String alias : aliases) {
                    if (alias == null) {
                        continue;
                    }
                    String cleaned = alias.trim();
                    if (!cleaned.isEmpty() && !cleaned.equalsIgnoreCase(canonical)) {
                        entries.add(new AliasEntry(cleaned, canonical));
                    }
                }
            }
        }
        // 按别名长度降序排列，避免短词抢先匹配覆盖长词
        entries.sort(Comparator.comparingInt((AliasEntry e) -> e.alias().length()).reversed());

        List<CompiledRule> compiled = new ArrayList<>(entries.size());
        for (AliasEntry item : entries) {
            String quoted = Pattern.quote(item.alias());
            Pattern pattern;
            if (ASCII_WORD_PATTERN.matcher(item.alias()).matches()) {
                pattern = Pattern.compile("(?<![A-Za-z0-9])" + quoted + "(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE);
            } else {
                pattern = Pattern.compile(quoted, Pattern.CASE_INSENSITIVE);
            }
            compiled.add(new CompiledRule(pattern, item.canonical()));
        }
        this.rules = List.copyOf(compiled);
    }

    public static TerminologyPolisher empty() {
        return new TerminologyPolisher(Map.of());
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    public static TerminologyPolisher fromJson(Path path) throws IOException {
        Map<String, List<String>> data = OBJECT_MAPPER.readValue(
                path.toFile(),
                new TypeReference<Map<String, List<String>>>() {
                }
        );
        return new TerminologyPolisher(data);
    }

    public PolishResult polish(String rawText) {
        if (rawText == null || rawText.isEmpty() || rules.isEmpty()) {
            return new PolishResult(rawText == null ? "" : rawText, Map.of());
        }
        String text = rawText;
        Map<String, Integer> counts = new LinkedHashMap<>();

        for (CompiledRule rule : rules) {
            Matcher matcher = rule.pattern().matcher(text);
            int hitCount = 0;
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                hitCount++;
                matcher.appendReplacement(sb, Matcher.quoteReplacement(rule.canonical()));
            }
            if (hitCount > 0) {
                matcher.appendTail(sb);
                text = sb.toString();
                counts.merge(rule.canonical(), hitCount, Integer::sum);
            }
        }
        return new PolishResult(text, counts);
    }
}
