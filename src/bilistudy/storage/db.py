"""SQLite 本地存储与中文友好 FTS5 索引层。"""

from __future__ import annotations

import re
import sqlite3
from pathlib import Path

from bilistudy.models import Chunk

_TOKEN_RE = re.compile(r"[A-Za-z0-9_+#.-]+|[\u4e00-\u9fff]+")


def tokenize_for_fts(text: str) -> str:
    """将中英混合文本转换为适合 SQLite FTS5 BM25 的空格分词串。

    - 英文/数字/技术缩写（如 vibe, coding, sdd, c++）转小写整词保留；
    - 中文连续片段切分为单字 + 二元词组（bigram），兼顾召回率与短语精确度。
    """
    tokens: list[str] = []
    for match in _TOKEN_RE.finditer(text):
        seg = match.group(0)
        if "\u4e00" <= seg[0] <= "\u9fff":
            if len(seg) == 1:
                tokens.append(seg)
            else:
                # 保留单字 + bigram，提高短语 BM25 区分度
                for ch in seg:
                    tokens.append(ch)
                for i in range(len(seg) - 1):
                    tokens.append(seg[i : i + 2])
        else:
            cleaned = seg.lower().strip(".-")
            if cleaned:
                tokens.append(cleaned)
    return " ".join(tokens)


SCHEMA_SQL = """
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS courses (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    bvid TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL,
    total_duration REAL DEFAULT 0,
    created_at TEXT DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS videos (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    course_id INTEGER NOT NULL REFERENCES courses(id) ON DELETE CASCADE,
    part_index INTEGER NOT NULL,
    title TEXT NOT NULL,
    duration REAL DEFAULT 0,
    sub_source TEXT DEFAULT 'bili_ai',
    status TEXT DEFAULT 'indexed',
    UNIQUE(course_id, part_index)
);

CREATE TABLE IF NOT EXISTS chunks (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    video_id INTEGER NOT NULL REFERENCES videos(id) ON DELETE CASCADE,
    role TEXT NOT NULL CHECK(role IN ('parent', 'child')),
    parent_id INTEGER REFERENCES chunks(id) ON DELETE CASCADE,
    start_sec REAL NOT NULL,
    end_sec REAL NOT NULL,
    raw_text TEXT NOT NULL,
    polished_text TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_chunks_video_role ON chunks(video_id, role);
CREATE INDEX IF NOT EXISTS idx_chunks_parent ON chunks(parent_id);

CREATE VIRTUAL TABLE IF NOT EXISTS chunks_fts USING fts5(
    chunk_id UNINDEXED,
    video_id UNINDEXED,
    tokenized_text,
    tokenize='unicode61'
);

CREATE TABLE IF NOT EXISTS agent_traces (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    task_type TEXT NOT NULL,
    query TEXT NOT NULL,
    retrieved_ids TEXT DEFAULT '[]',
    degraded INTEGER DEFAULT 0,
    citation_valid INTEGER DEFAULT 1,
    latency_ms REAL DEFAULT 0,
    created_at TEXT DEFAULT (datetime('now'))
);
"""


class StudyDB:
    def __init__(self, db_path: Path | str) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(str(self.db_path))
        self.conn.row_factory = sqlite3.Row
        self.conn.executescript(SCHEMA_SQL)

    def close(self) -> None:
        self.conn.close()

    def __enter__(self) -> StudyDB:
        return self

    def __exit__(self, *args: object) -> None:
        self.close()

    def upsert_course(self, bvid: str, title: str, total_duration: float = 0.0) -> int:
        with self.conn:
            self.conn.execute(
                """
                INSERT INTO courses (bvid, title, total_duration)
                VALUES (?, ?, ?)
                ON CONFLICT(bvid) DO UPDATE SET
                    title = excluded.title,
                    total_duration = CASE WHEN excluded.total_duration > 0 THEN excluded.total_duration ELSE courses.total_duration END
                """,
                (bvid, title, total_duration),
            )
        row = self.conn.execute("SELECT id FROM courses WHERE bvid = ?", (bvid,)).fetchone()
        return int(row["id"])

    def upsert_video(
        self,
        course_id: int,
        part_index: int,
        title: str,
        duration: float = 0.0,
        sub_source: str = "bili_ai",
    ) -> int:
        with self.conn:
            self.conn.execute(
                """
                INSERT INTO videos (course_id, part_index, title, duration, sub_source, status)
                VALUES (?, ?, ?, ?, ?, 'indexed')
                ON CONFLICT(course_id, part_index) DO UPDATE SET
                    title = excluded.title,
                    duration = excluded.duration,
                    sub_source = excluded.sub_source,
                    status = 'indexed'
                """,
                (course_id, part_index, title, duration, sub_source),
            )
        row = self.conn.execute(
            "SELECT id FROM videos WHERE course_id = ? AND part_index = ?",
            (course_id, part_index),
        ).fetchone()
        return int(row["id"])

    def replace_video_chunks(
        self,
        video_id: int,
        parents: list[Chunk],
        children: list[Chunk],
        use_polished_for_fts: bool = True,
    ) -> tuple[int, int]:
        """幂等替换某个分 P 的父子时间片及 FTS5 索引。"""
        with self.conn:
            self.conn.execute("DELETE FROM chunks_fts WHERE video_id = ?", (video_id,))
            self.conn.execute("DELETE FROM chunks WHERE video_id = ?", (video_id,))

            parent_db_ids: list[int] = []
            for p in parents:
                cur = self.conn.execute(
                    """
                    INSERT INTO chunks (video_id, role, parent_id, start_sec, end_sec, raw_text, polished_text)
                    VALUES (?, 'parent', NULL, ?, ?, ?, ?)
                    """,
                    (video_id, p.start_sec, p.end_sec, p.raw_text, p.polished_text),
                )
                parent_db_ids.append(int(cur.lastrowid))

            child_count = 0
            for c in children:
                pid = (
                    parent_db_ids[c.parent_index]
                    if c.parent_index is not None and 0 <= c.parent_index < len(parent_db_ids)
                    else None
                )
                cur = self.conn.execute(
                    """
                    INSERT INTO chunks (video_id, role, parent_id, start_sec, end_sec, raw_text, polished_text)
                    VALUES (?, 'child', ?, ?, ?, ?, ?)
                    """,
                    (video_id, pid, c.start_sec, c.end_sec, c.raw_text, c.polished_text),
                )
                cid = int(cur.lastrowid)
                index_source = c.polished_text if use_polished_for_fts else c.raw_text
                self.conn.execute(
                    "INSERT INTO chunks_fts (chunk_id, video_id, tokenized_text) VALUES (?, ?, ?)",
                    (cid, video_id, tokenize_for_fts(index_source)),
                )
                child_count += 1

        return len(parent_db_ids), child_count

    def log_trace(
        self,
        task_type: str,
        query: str,
        retrieved_ids: list[int],
        degraded: bool = False,
        citation_valid: bool = True,
        latency_ms: float = 0.0,
    ) -> None:
        with self.conn:
            self.conn.execute(
                """
                INSERT INTO agent_traces (task_type, query, retrieved_ids, degraded, citation_valid, latency_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (
                    task_type,
                    query,
                    str(retrieved_ids),
                    1 if degraded else 0,
                    1 if citation_valid else 0,
                    round(latency_ms, 2),
                ),
            )
