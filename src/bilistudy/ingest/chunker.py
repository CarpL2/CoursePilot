"""父子时间片（Parent-Child）切分模块。

- Child Chunk（默认 45s）：粒度细、时间锚点精准，用于 FTS5/向量检索。
- Parent Chunk（默认 300s）：聚合多个 Child，作为命中后的上下文理解单元（Small-to-Big）。
"""

from __future__ import annotations

from bilistudy.ingest.polish import TerminologyPolisher
from bilistudy.models import Chunk, SubtitleSegment


def _group_by_window(
    segments: list[SubtitleSegment], window_sec: float
) -> list[tuple[float, float, str]]:
    if not segments:
        return []
    groups: list[tuple[float, float, str]] = []
    cur_start = segments[0].start_sec
    cur_end = segments[0].end_sec
    buf: list[str] = [segments[0].text]

    for seg in segments[1:]:
        if seg.end_sec - cur_start > window_sec and buf:
            groups.append((cur_start, cur_end, " ".join(buf)))
            cur_start = seg.start_sec
            cur_end = seg.end_sec
            buf = [seg.text]
        else:
            cur_end = max(cur_end, seg.end_sec)
            buf.append(seg.text)

    if buf:
        groups.append((cur_start, cur_end, " ".join(buf)))
    return groups


def build_parent_child_chunks(
    segments: list[SubtitleSegment],
    polisher: TerminologyPolisher | None = None,
    child_window_sec: float = 45.0,
    parent_window_sec: float = 300.0,
) -> tuple[list[Chunk], list[Chunk], dict[str, int]]:
    """从字幕片段构建父子时间片，返回 (parents, children, total_polish_counts)。"""
    if not segments:
        return [], [], {}

    polisher = polisher or TerminologyPolisher()
    total_counts: dict[str, int] = {}

    child_groups = _group_by_window(segments, child_window_sec)
    parent_groups = _group_by_window(segments, parent_window_sec)

    parents: list[Chunk] = []
    for p_start, p_end, p_raw in parent_groups:
        p_res = polisher.polish(p_raw)
        parents.append(
            Chunk(
                role="parent",
                start_sec=p_start,
                end_sec=p_end,
                raw_text=p_raw,
                polished_text=p_res.polished_text,
            )
        )

    children: list[Chunk] = []
    for c_start, c_end, c_raw in child_groups:
        c_res = polisher.polish(c_raw)
        for k, v in c_res.replacements.items():
            total_counts[k] = total_counts.get(k, 0) + v

        # 绑定到覆盖当前 child 中点时间（或起始时间最近）的 parent
        mid = (c_start + c_end) / 2.0
        parent_idx = 0
        for idx, p in enumerate(parents):
            if p.start_sec <= mid <= p.end_sec:
                parent_idx = idx
                break
            if p.start_sec <= c_start:
                parent_idx = idx

        children.append(
            Chunk(
                role="child",
                start_sec=c_start,
                end_sec=c_end,
                raw_text=c_raw,
                polished_text=c_res.polished_text,
                parent_index=parent_idx,
            )
        )

    return parents, children, total_counts
