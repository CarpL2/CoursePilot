package com.bilistudy.agent;

import com.bilistudy.model.SearchHit;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 分层上下文组装器：去重命中片段、按字符预算裁剪 Parent 上下文，并打上唯一 [E1]..[En] 证据编号。
 * 不变量：预算裁剪绝不破坏 [E#] 证据配对完整性。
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
                    trimmedParent = parent.substring(0, remainingForParent) + "...";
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
}
