"""解析 .srt 字幕文件与本地 Whisper .json 转写文件。"""

from __future__ import annotations

import json
import re
from pathlib import Path

from bilistudy.models import SubtitleSegment

_SRT_TIME_RE = re.compile(
    r"(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"
)


def _to_seconds(h: str, m: str, s: str, ms: str) -> float:
    ms_val = int(ms.ljust(3, "0")[:3])
    return round(int(h) * 3600 + int(m) * 60 + int(s) + ms_val / 1000.0, 3)


def parse_srt_text(content: str) -> list[SubtitleSegment]:
    """解析 SRT 纯文本为 SubtitleSegment 列表。"""
    blocks = re.split(r"\r?\n\s*\r?\n", content.strip())
    segments: list[SubtitleSegment] = []

    for block in blocks:
        lines = [ln.strip() for ln in block.splitlines() if ln.strip()]
        if not lines:
            continue

        time_line_idx = -1
        match = None
        for idx, line in enumerate(lines):
            m = _SRT_TIME_RE.search(line)
            if m:
                time_line_idx = idx
                match = m
                break

        if match is None:
            continue

        start_sec = _to_seconds(*match.groups()[:4])
        end_sec = _to_seconds(*match.groups()[4:])
        text = " ".join(lines[time_line_idx + 1 :]).strip()
        if text:
            segments.append(SubtitleSegment(start_sec=start_sec, end_sec=end_sec, text=text))

    return segments


def parse_srt_file(path: Path | str) -> list[SubtitleSegment]:
    text = Path(path).read_text(encoding="utf-8-sig")
    return parse_srt_text(text)


def parse_whisper_json(path: Path | str) -> list[SubtitleSegment]:
    payload = json.loads(Path(path).read_text(encoding="utf-8"))
    raw_segments = payload.get("segments", [])
    segments: list[SubtitleSegment] = []
    for item in raw_segments:
        text = str(item.get("text", "")).strip()
        if text:
            segments.append(
                SubtitleSegment(
                    start_sec=round(float(item["start"]), 3),
                    end_sec=round(float(item["end"]), 3),
                    text=text,
                )
            )
    return segments
