"""BiliStudy Phase 1 命令行入口：字幕入库与 BM25 精确时间戳检索。"""

from __future__ import annotations

import argparse
from pathlib import Path

from bilistudy.ingest.chunker import build_parent_child_chunks
from bilistudy.ingest.polish import TerminologyPolisher
from bilistudy.ingest.srt_parser import parse_srt_file, parse_whisper_json
from bilistudy.retrieval.search import search_bm25
from bilistudy.storage.db import StudyDB


def _fmt_time(sec: float) -> str:
    s = int(sec)
    return f"{s // 60:02d}:{s % 60:02d}"


def cmd_ingest(args: argparse.Namespace) -> None:
    sub_path = Path(args.subtitle)
    if sub_path.suffix.lower() == ".json":
        segments = parse_whisper_json(sub_path)
        sub_source = "whisper"
    else:
        segments = parse_srt_file(sub_path)
        sub_source = "bili_ai"

    polisher = (
        TerminologyPolisher.from_json(args.glossary)
        if args.glossary and not args.no_polish
        else TerminologyPolisher()
    )
    parents, children, polish_counts = build_parent_child_chunks(
        segments,
        polisher=polisher,
        child_window_sec=args.child_window,
        parent_window_sec=args.parent_window,
    )

    duration = segments[-1].end_sec if segments else 0.0
    with StudyDB(args.db) as db:
        course_id = db.upsert_course(args.bvid, args.course_title, duration)
        video_id = db.upsert_video(course_id, args.part, args.video_title, duration, sub_source)
        p_cnt, c_cnt = db.replace_video_chunks(
            video_id,
            parents,
            children,
            use_polished_for_fts=not args.no_polish,
        )

    print(f"入库完成: {args.bvid} P{args.part} ({sub_source})")
    print(f"原始字幕段: {len(segments)} | Parent 章节: {p_cnt} | Child 检索片: {c_cnt}")
    print(f"术语纠偏统计: {polish_counts or '无替换'}")


def cmd_search(args: argparse.Namespace) -> None:
    with StudyDB(args.db) as db:
        hits = search_bm25(db, args.query, top_k=args.top_k, bvid=args.bvid)

    if not hits:
        print(f"未找到与「{args.query}」相关的片段。")
        return

    print(f"查询「{args.query}」共命中 {len(hits)} 条：\n")
    for idx, h in enumerate(hits, start=1):
        print(
            f"[{idx}] score={h.score} | P{h.part_index} {_fmt_time(h.start_sec)}-{_fmt_time(h.end_sec)} "
            f"| 命中词: {h.matched_terms}"
        )
        print(f"    跳转: {h.jump_url}")
        preview = h.child_text[:140] + ("..." if len(h.child_text) > 140 else "")
        print(f"    片段: {preview}\n")


def main() -> None:
    parser = argparse.ArgumentParser(prog="bilistudy", description="BiliStudy 本地课程索引与检索 CLI")
    parser.add_argument("--db", default="data/bilistudy.db", help="SQLite 数据库路径")
    sub = parser.add_subparsers(dest="command", required=True)

    p_in = sub.add_parser("ingest", help="导入单个分 P 的 .srt 或 Whisper .json 字幕")
    p_in.add_argument("--bvid", required=True, help="B站 BV 号，如 BV1vcSczNEGb")
    p_in.add_argument("--course-title", required=True, help="课程标题")
    p_in.add_argument("--part", type=int, default=1, help="分 P 序号（默认 1）")
    p_in.add_argument("--video-title", required=True, help="分 P 标题")
    p_in.add_argument("--subtitle", required=True, help="SRT 或 Whisper JSON 文件路径")
    p_in.add_argument("--glossary", help="术语纠偏 JSON 词表路径")
    p_in.add_argument("--no-polish", action="store_true", help="关闭术语纠偏（用于消融对比）")
    p_in.add_argument("--child-window", type=float, default=45.0)
    p_in.add_argument("--parent-window", type=float, default=300.0)
    p_in.set_defaults(func=cmd_ingest)

    p_q = sub.add_parser("search", help="按关键词检索并输出精确跳转时间戳")
    p_q.add_argument("query", help="查询词或问题")
    p_q.add_argument("--bvid", help="限定某个课程 BV 号")
    p_q.add_argument("--top-k", type=int, default=5)
    p_q.set_defaults(func=cmd_search)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
