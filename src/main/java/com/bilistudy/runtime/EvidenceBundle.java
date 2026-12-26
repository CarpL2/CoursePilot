package com.bilistudy.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次 Agent 调用组装出的有界证据包（经预算裁剪，按 E1..En 顺序编号）。
 */
public record EvidenceBundle(
        List<EvidenceItem> items,
        boolean budgetTruncated
) {
    public boolean isEmpty() {
        return items == null || items.isEmpty();
    }

    public Map<String, EvidenceItem> byId() {
        Map<String, EvidenceItem> map = new LinkedHashMap<>();
        if (items != null) {
            for (EvidenceItem item : items) {
                map.put(item.id().toUpperCase(), item);
            }
        }
        return map;
    }

    public String toPromptContext() {
        if (isEmpty()) {
            return "(无可用课程证据)";
        }
        StringBuilder sb = new StringBuilder();
        for (EvidenceItem item : items) {
            sb.append("[").append(item.id()).append("] ")
                    .append(item.formatRange())
                    .append(" 《").append(item.videoTitle()).append("》\n")
                    .append("精确片段: ").append(item.childText()).append("\n");
            if (item.parentContext() != null && !item.parentContext().isBlank()
                    && !item.parentContext().equals(item.childText())) {
                sb.append("所属章节上下文: ").append(item.parentContext()).append("\n");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }
}
