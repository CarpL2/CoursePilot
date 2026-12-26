"""使用本地 faster-whisper-small 模型将课程音频转写为带时间戳的 JSON 字幕。"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

from faster_whisper import WhisperModel


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("audio", help="输入音频文件路径")
    parser.add_argument(
        "--model-dir",
        default=r"d:\last-interview\.tools\models\faster-whisper-small",
        help="本地 faster-whisper 模型目录",
    )
    parser.add_argument("--out", help="输出 JSON 路径（默认同目录 transcript.json）")
    args = parser.parse_args()

    audio_path = Path(args.audio)
    out_path = Path(args.out) if args.out else audio_path.with_name("transcript.json")

    t0 = time.perf_counter()
    model = WhisperModel(args.model_dir, device="cpu", compute_type="int8")
    segments_iter, info = model.transcribe(
        str(audio_path),
        language="zh",
        vad_filter=True,
        beam_size=1,
    )

    segments = []
    for seg in segments_iter:
        text = seg.text.strip()
        if text:
            segments.append(
                {
                    "start": round(seg.start, 2),
                    "end": round(seg.end, 2),
                    "text": text,
                }
            )

    elapsed = round(time.perf_counter() - t0, 2)
    payload = {
        "audio": str(audio_path),
        "duration_sec": round(info.duration, 2),
        "elapsed_sec": elapsed,
        "realtime_factor": round(info.duration / elapsed, 2) if elapsed > 0 else 0,
        "segment_count": len(segments),
        "segments": segments,
    }
    out_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"音频时长: {payload['duration_sec']}s | 转写耗时: {elapsed}s | 倍速: {payload['realtime_factor']}x")
    print(f"共 {len(segments)} 段，已保存至: {out_path}\n")
    for s in segments[:12]:
        m, sec = divmod(int(s["start"]), 60)
        print(f"[{m:02d}:{sec:02d}] {s['text']}")


if __name__ == "__main__":
    main()
