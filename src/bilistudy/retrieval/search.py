"""基于 SQLite FTS5 BM25 的检索与 Small-to-Big 父章节扩展。"""

from __future__ import annotations

import time

from bilistudy.models import SearchHit
from bilistudy.storage.db import StudyDB, tokenize_for_fts


def build_bilibili_jump_url(bvid: str, part_index: int, start_sec: float) -> str:
    sec = max(0, int(start_sec))
    return f"https://www.bilibili.com/video/{bvid}?p={part_index}&t={sec}"


def _build_fts_query(query: str) -> tuple[str, list[str]]:
    raw_tokens = tokenize_for_fts(query).split()
    # 去重保序；优先保留英文词和中文二元词，避免单字噪音淹没精准短语
    dedup: list[str] = []
    seen: set[str] = set()
    for t in raw_tokens:
        if t not in seen:
            seen.add(t)
            dedup.append(t)

    # 若包含多字/英文词元，则过滤掉孤立中文单字（当查询全是单字时除外）
    rich = [t for t in dedup if len(t) >= 2 or t.isascii()]
    chosen = rich if rich else dedup
    if not chosen:
        return "", []

    # 双引号转义，防止 c++、b+、- 等触发 FTS5 语法错误
    escaped = ['"' + t.replace('"', '""') + '"' for t in chosen]
    return " OR ".join(escaped), chosen


def search_bm25(
    db: StudyDB,
    query: str,
    top_k: int = 5,
    bvid: str | None = None,
) -> list[SearchHit]:
    """在 chunks_fts 上执行 BM25 检索，并扩展回所属 Parent 章节。"""
    t0 = time.perf_counter()
    fts_expr, terms = _build_fts_query(query)
    if not fts_expr:
        return []

    sql = """
    SELECT
        c.id AS chunk_id,
        co.bvid AS bvid,
        co.title AS course_title,
        v.part_index AS part_index,
        v.title AS video_title,
        c.start_sec AS start_sec,
        c.end_sec AS end_sec,
        c.polished_text AS child_text,
        c.raw_text AS child_raw_text,
        COALESCE(p.polished_text, c.polished_text) AS parent_text,
        bm25(chunks_fts) AS raw_bm25
    FROM chunks_fts
    JOIN chunks c ON c.id = chunks_fts.chunk_id
    LEFT JOIN chunks p ON p.id = c.parent_id
    JOIN videos v ON v.id = c.video_id
    JOIN courses co ON co.id = v.course_id
    WHERE chunks_fts MATCH ?
    """
    params: list[object] = [fts_expr]
    if bvid:
        sql += " AND co.bvid = ?"
        params.append(bvid)

    sql += " ORDER BY raw_bm25 ASC LIMIT ?"
    params.append(top_k)

    rows = db.conn.execute(sql, params).fetchall()
    hits: list[SearchHit] = []
    for r in rows:
        child_lower = str(r["child_text"]).lower()
        matched = [t for t in terms if t.lower() in child_lower]
        hits.append(
            SearchHit(
                chunk_id=int(r["chunk_id"]),
                bvid=str(r["bvid"]),
                course_title=str(r["course_title"]),
                part_index=int(r["part_index"]),
                video_title=str(r["video_title"]),
                start_sec=float(r["start_sec"]),
                end_sec=float(r["end_sec"]),
                score=round(-float(r["raw_bm25"]), 4),
                child_text=str(r["child_text"]),
                child_raw_text=str(r["child_raw_text"]),
                parent_text=str(r["parent_text"]),
                jump_url=build_bilibili_jump_url(
                    str(r["bvid"]), int(r["part_index"]), float(r["start_sec"])
                ),
                matched_terms=matched,
            )
        )

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    db.log_trace(
        task_type="bm25_search",
        query=query,
        retrieved_ids=[h.chunk_id for h in hits],
        degraded=False,
        citation_valid=True,
        latency_ms=elapsed_ms,
    )
    return hits
