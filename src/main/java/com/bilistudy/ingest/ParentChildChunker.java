package com.bilistudy.ingest;

import com.bilistudy.model.Chunk;
import com.bilistudy.model.SubtitleSegment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 父子时间片（Parent-Child）切分模块。
 * - Child Chunk（默认 45s）：粒度细、时间锚点精准，用于 FTS5/向量检索。
 * - Parent Chunk（默认 300s）：聚合多个 Child，作为命中后的上下文理解单元（Small-to-Big）。
 */
public final class ParentChildChunker {

    public record ChunkBundle(
            List<Chunk> parents,
            List<Chunk> children,
            Map<String, Integer> totalPolishCounts
    ) {
    }

    private record TimeGroup(double startSec, double endSec, String rawText) {
    }

    private ParentChildChunker() {
    }

    public static ChunkBundle build(
            List<SubtitleSegment> segments,
            TerminologyPolisher polisher,
            double childWindowSec,
            double parentWindowSec
    ) {
        if (segments == null || segments.isEmpty()) {
            return new ChunkBundle(List.of(), List.of(), Map.of());
        }
        TerminologyPolisher activePolisher = polisher != null ? polisher : TerminologyPolisher.empty();
        Map<String, Integer> totalCounts = new LinkedHashMap<>();

        List<TimeGroup> childGroups = groupByWindow(segments, childWindowSec);
        List<TimeGroup> parentGroups = groupByWindow(segments, parentWindowSec);

        List<Chunk> parents = new ArrayList<>(parentGroups.size());
        for (TimeGroup pg : parentGroups) {
            TerminologyPolisher.PolishResult polished = activePolisher.polish(pg.rawText());
            parents.add(Chunk.parent(pg.startSec(), pg.endSec(), pg.rawText(), polished.polishedText()));
        }

        List<Chunk> children = new ArrayList<>(childGroups.size());
        for (TimeGroup cg : childGroups) {
            TerminologyPolisher.PolishResult polished = activePolisher.polish(cg.rawText());
            polished.replacements().forEach((k, v) -> totalCounts.merge(k, v, Integer::sum));

            double mid = (cg.startSec() + cg.endSec()) / 2.0;
            int parentIdx = 0;
            for (int i = 0; i < parents.size(); i++) {
                Chunk p = parents.get(i);
                if (p.startSec() <= mid && mid <= p.endSec()) {
                    parentIdx = i;
                    break;
                }
                if (p.startSec() <= cg.startSec()) {
                    parentIdx = i;
                }
            }
            children.add(Chunk.child(cg.startSec(), cg.endSec(), cg.rawText(), polished.polishedText(), parentIdx));
        }

        return new ChunkBundle(parents, children, totalCounts);
    }

    private static List<TimeGroup> groupByWindow(List<SubtitleSegment> segments, double windowSec) {
        List<TimeGroup> groups = new ArrayList<>();
        double curStart = segments.get(0).startSec();
        double curEnd = segments.get(0).endSec();
        StringBuilder buf = new StringBuilder(segments.get(0).text());

        for (int i = 1; i < segments.size(); i++) {
            SubtitleSegment seg = segments.get(i);
            if (seg.endSec() - curStart > windowSec && !buf.isEmpty()) {
                groups.add(new TimeGroup(curStart, curEnd, buf.toString()));
                curStart = seg.startSec();
                curEnd = seg.endSec();
                buf = new StringBuilder(seg.text());
            } else {
                curEnd = Math.max(curEnd, seg.endSec());
                if (!buf.isEmpty()) {
                    buf.append(' ');
                }
                buf.append(seg.text());
            }
        }
        if (!buf.isEmpty()) {
            groups.add(new TimeGroup(curStart, curEnd, buf.toString()));
        }
        return groups;
    }
}
