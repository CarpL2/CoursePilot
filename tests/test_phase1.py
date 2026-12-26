"""Phase 1 核心模块单元测试（覆盖解析、术语纠偏、父子时间片、FTS5 检索与幂等入库）。"""

from __future__ import annotations

from pathlib import Path

from bilistudy.ingest.chunker import build_parent_child_chunks
from bilistudy.ingest.polish import TerminologyPolisher
from bilistudy.ingest.srt_parser import parse_srt_text
from bilistudy.retrieval.search import build_bilibili_jump_url, search_bm25
from bilistudy.storage.db import StudyDB, tokenize_for_fts

SAMPLE_SRT = """1
00:00:00,080 --> 00:00:05,560
大家好，今天讲 SDD 规范驱动编程

2
00:00:25,630 --> 00:00:33,800
很多同学每天都在使用 web coding，但是采用 SDD 的外部coding 很少

3
00:01:10,000 --> 00:01:25,000
接下来我们看 Redis 的 RDB 和 AOF 持久化机制
"""


def test_parse_srt_text() -> None:
    segs = parse_srt_text(SAMPLE_SRT)
    assert len(segs) == 3
    assert segs[0].start_sec == 0.08
    assert segs[0].end_sec == 5.56
    assert "SDD" in segs[0].text
    assert segs[2].start_sec == 70.0


def test_terminology_polisher_preserves_raw_and_counts() -> None:
    polisher = TerminologyPolisher({"Vibe Coding": ["web coding", "外部coding"]})
    raw = "每天都在使用 web coding，采用外部coding 很少"
    res = polisher.polish(raw)
    assert raw == "每天都在使用 web coding，采用外部coding 很少"
    assert res.polished_text == "每天都在使用 Vibe Coding，采用Vibe Coding 很少"
    assert res.replacements == {"Vibe Coding": 2}


def test_tokenize_for_fts_mixed_zh_en() -> None:
    tokens = tokenize_for_fts("Vibe Coding 与 规范驱动编程 C++").split()
    assert "vibe" in tokens
    assert "coding" in tokens
    assert "c++" in tokens
    assert "规范" in tokens
    assert "驱动" in tokens


def test_parent_child_and_bm25_ablation(tmp_path: Path) -> None:
    segs = parse_srt_text(SAMPLE_SRT)
    db_path = tmp_path / "test.db"

    # 1. 不开术语纠偏：查 "Vibe Coding" 不应命中 "web coding"
    parents_raw, children_raw, _ = build_parent_child_chunks(
        segs, polisher=TerminologyPolisher(), child_window_sec=30.0, parent_window_sec=120.0
    )
    with StudyDB(db_path) as db:
        cid = db.upsert_course("BV1TEST", "SDD 课程", 85.0)
        vid = db.upsert_video(cid, 1, "P1 介绍", 85.0, "bili_ai")
        db.replace_video_chunks(vid, parents_raw, children_raw, use_polished_for_fts=False)
        # 1. 不开术语纠偏：查 "Vibe" 为空；查 "Vibe Coding" 只能沾边命中 "coding"，漏掉 "vibe"
        assert search_bm25(db, "Vibe", top_k=3) == []
        hits_before = search_bm25(db, "Vibe Coding", top_k=3)
        assert len(hits_before) == 1
        assert hits_before[0].matched_terms == ["coding"]

        # 2. 开启术语纠偏并幂等重导：查 "Vibe Coding" 应精准命中，且不产生重复行
        polisher = TerminologyPolisher({"Vibe Coding": ["web coding", "外部coding"]})
        parents_ok, children_ok, counts = build_parent_child_chunks(
            segs, polisher=polisher, child_window_sec=30.0, parent_window_sec=120.0
        )
        assert counts["Vibe Coding"] == 2
        db.replace_video_chunks(vid, parents_ok, children_ok, use_polished_for_fts=True)

        # 验证幂等替换没有残留旧记录
        total_chunks = db.conn.execute("SELECT COUNT(*) FROM chunks").fetchone()[0]
        assert total_chunks == len(parents_ok) + len(children_ok)

        hits_after = search_bm25(db, "Vibe Coding", top_k=3)
        assert len(hits_after) == 1
        hit = hits_after[0]
        assert hit.bvid == "BV1TEST"
        assert hit.part_index == 1
        assert hit.start_sec == 25.63
        assert hit.jump_url == build_bilibili_jump_url("BV1TEST", 1, 25.63)
        assert "web coding" in hit.child_raw_text  # 原始文本完整保留
        assert "Vibe Coding" in hit.child_text
        assert "Redis" in hit.parent_text  # Small-to-Big 父章节包含上下文

        # 验证中文专有名词检索
        hits_redis = search_bm25(db, "持久化机制", top_k=3)
        assert len(hits_redis) == 1
        assert hits_redis[0].start_sec == 70.0

        # 验证 agent_traces 已记录（前 2 次 + 后 2 次 = 4 条）
        trace_count = db.conn.execute("SELECT COUNT(*) FROM agent_traces").fetchone()[0]
        assert trace_count == 4
