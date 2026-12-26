"""核心数据结构定义。"""

from __future__ import annotations

from dataclasses import dataclass, field


@dataclass(frozen=True)
class SubtitleSegment:
    """单条带时间戳的原始字幕/转写片段。"""

    start_sec: float
    end_sec: float
    text: str


@dataclass
class Chunk:
    """父子时间片单元。"""

    role: str  # "parent" | "child"
    start_sec: float
    end_sec: float
    raw_text: str
    polished_text: str
    parent_index: int | None = None  # 仅用于内存构建阶段指向所属 parent 序号
    chunk_id: int | None = None
    parent_id: int | None = None


@dataclass(frozen=True)
class SearchHit:
    """单条检索命中结果（含父章节上下文与可点击跳转链接）。"""

    chunk_id: int
    bvid: str
    course_title: str
    part_index: int
    video_title: str
    start_sec: float
    end_sec: float
    score: float
    child_text: str
    child_raw_text: str
    parent_text: str
    jump_url: str
    matched_terms: list[str] = field(default_factory=list)
