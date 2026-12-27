package com.bilistudy.agent;

import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 分层上下文组装器：
 * 1. 去重命中片段、以命中 Child 为中心向两侧对称扩展 Parent 窗口（替代粗暴末尾截断）
 * 2. 打上唯一 [E1]..[En] 可校验视频证据编号
 * 3. 多源编排：将考纲重点、个人历史薄弱点作为独立只读区块注入，严禁混入 [E#] 编号体系
 */
public final class ContextAssembler {

    private ContextAssembler() {
    }

    public static EvidenceBundle assemble(List<SearchHit> hits, int maxContextChars) {
        if (hits == null || hits.isEmpty()) {
            return new EvidenceBundle(List.of(), false);
        }
        int budget = Math.max(500, maxContextChars);
        int used = 0;
        boolean truncated = false;

        Set<Long> seenChunks = new LinkedHashSet<>();
        List<EvidenceItem> items = new ArrayList<>();
        int index = 1;

        for (SearchHit hit : hits) {
            if (!seenChunks.add(hit.chunkId())) {
                continue;
            }
            String child = hit.childText() == null ? "" : hit.childText();
            String parent = hit.parentText() == null ? "" : hit.parentText();

            int childCost = child.length() + 80;
            if (!items.isEmpty() && used + childCost > budget) {
                truncated = true;
                break;
            }

            int remainingForParent = budget - used - childCost;
            String trimmedParent = "";
            if (remainingForParent > 120 && !parent.isBlank() && !parent.equals(child)) {
                if (parent.length() <= remainingForParent) {
                    trimmedParent = parent;
                } else {
                    trimmedParent = extractCenteredWindow(parent, child, remainingForParent);
                    truncated = true;
                }
            }

            items.add(new EvidenceItem(
                    "E" + index,
                    hit.chunkId(),
                    hit.bvid(),
                    hit.partIndex(),
                    hit.videoTitle(),
                    hit.startSec(),
                    hit.endSec(),
                    child,
                    trimmedParent,
                    hit.jumpUrl()
            ));
            used += childCost + trimmedParent.length();
            index++;
        }

        return new EvidenceBundle(List.copyOf(items), truncated);
    }

    /**
     * 以命中的 child 文本为中心，在 parent 大段上下文中向前后对称扩展窗口，最大化保留邻近语境。
     */
    public static String extractCenteredWindow(String parent, String child, int maxChars) {
        if (parent == null || parent.isEmpty()) {
            return "";
        }
        if (maxChars <= 0 || parent.length() <= maxChars) {
            return parent;
        }
        String cleanChild = child == null ? "" : child.trim();
        int pos = -1;
        int matchLen = 0;
        if (!cleanChild.isEmpty()) {
            pos = parent.indexOf(cleanChild);
            if (pos >= 0) {
                matchLen = cleanChild.length();
            } else if (cleanChild.length() >= 12) {
                String anchor = cleanChild.substring(0, Math.min(24, cleanChild.length()));
                pos = parent.indexOf(anchor);
                if (pos >= 0) {
                    matchLen = anchor.length();
                }
            }
        }

        if (pos < 0) {
            return parent.substring(0, maxChars) + "...";
        }

        int extra = Math.max(0, maxChars - matchLen);
        int leftAllowance = extra / 2;
        int rightAllowance = extra - leftAllowance;

        int winStart = Math.max(0, pos - leftAllowance);
        int winEnd = Math.min(parent.length(), pos + matchLen + rightAllowance);

        if (winStart == 0) {
            winEnd = Math.min(parent.length(), maxChars);
        } else if (winEnd == parent.length()) {
            winStart = Math.max(0, parent.length() - maxChars);
        }

        StringBuilder sb = new StringBuilder();
        if (winStart > 0) {
            sb.append("...");
        }
        sb.append(parent, winStart, winEnd);
        if (winEnd < parent.length()) {
            sb.append("...");
        }
        return sb.toString();
    }

    /**
     * 多源分层上下文编排：
     * - [E1]..[En] 区块为唯一可引用课程视频证据（供 CitationValidator 确定性校验）
     * - 考纲要点与个人薄弱点作为独立只读参考背景，不分配 [E#] 编号，防止污染时间戳校验
     */
    public static String toMultiSourcePromptContext(
            EvidenceBundle bundle,
            List<SyllabusItem> syllabusItems,
            List<WeaknessRecord> weaknesses
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("【可引用课程视频证据（回答中仅允许引用下方 [E#] 编号）】\n");
        sb.append(bundle == null ? "" : bundle.toPromptContext());

        if (syllabusItems != null && !syllabusItems.isEmpty()) {
            sb.append("\n【课程考纲相关要求（只读参考背景，严禁当作 [E#] 视频证据引用）】\n");
            int used = 0;
            for (SyllabusItem item : syllabusItems) {
                String page = (item.pageRef() != null && !item.pageRef().isBlank()) ? "(" + item.pageRef() + ") " : "";
                String line = "- " + page + item.topic()
                        + (item.detail() != null && !item.detail().isBlank() ? "：" + item.detail() : "") + "\n";
                if (used + line.length() > 800) {
                    break;
                }
                sb.append(line);
                used += line.length();
            }
        }

        if (weaknesses != null && !weaknesses.isEmpty()) {
            sb.append("\n【个人历史薄弱点提醒（只读参考背景，可在解释时重点强调，严禁当作 [E#] 视频证据引用）】\n");
            int used = 0;
            for (WeaknessRecord w : weaknesses) {
                String line = "- [历史错误 " + w.wrongCount() + " 次] " + w.topic()
                        + "（需注意要点：" + w.expectedPoints() + "）\n";
                if (used + line.length() > 600) {
                    break;
                }
                sb.append(line);
                used += line.length();
            }
        }

        return sb.toString();
    }
}
