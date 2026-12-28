"""
Step 0: B站课程视频数据验证脚本
验证：
1. 获取视频元数据（标题、时长、分P/章节、可用字幕列表）
2. 拉取带时间戳的字幕（需浏览器 Cookie 或 cookies.txt 才能拿到 AI 字幕）
3. 可选：下载低清视频流并用 ffmpeg 做翻页关键帧抽取
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path


def run_cmd(cmd: list[str], check: bool = True) -> subprocess.CompletedProcess[str]:
    print(f"\n>>> {' '.join(cmd)}")
    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if check and proc.returncode != 0:
        print(proc.stderr or proc.stdout, file=sys.stderr)
        raise RuntimeError(f"Command failed with exit code {proc.returncode}")
    return proc


def build_cookie_args(browser: str | None, cookies_file: str | None) -> list[str]:
    if cookies_file:
        return ["--cookies", cookies_file]
    if browser:
        return ["--cookies-from-browser", browser]
    return []


def inspect_metadata(
    yt_dlp: str, url: str, cookie_args: list[str], proxy_args: list[str], out_dir: Path
) -> dict:
    cmd = [yt_dlp, "--dump-single-json", "--flat-playlist", "--no-warnings", *proxy_args, *cookie_args, url]
    proc = run_cmd(cmd)
    info = json.loads(proc.stdout)

    meta_path = out_dir / "metadata.json"
    meta_path.write_text(json.dumps(info, ensure_ascii=False, indent=2), encoding="utf-8")

    title = info.get("title", "N/A")
    duration = info.get("duration") or 0
    uploader = info.get("uploader", "N/A")
    chapters = info.get("chapters") or []
    subtitles = info.get("subtitles") or {}
    auto_subs = info.get("automatic_captions") or {}
    entries = info.get("entries")

    print("\n=== 视频元数据 ===")
    print(f"标题: {title}")
    print(f"UP主: {uploader}")
    if entries:
        print(f"类型: 合集/多P，共 {len(entries)} 集")
    else:
        print(f"时长: {duration // 60}分{duration % 60}秒 ({duration}s)")
    print(f"章节数: {len(chapters)}")
    print(f"人工/官方字幕: {list(subtitles.keys()) or '无'}")
    print(f"自动/AI字幕: {list(auto_subs.keys()) or '无'}")
    print(f"完整元数据已保存: {meta_path}")
    return info


def _build_part_url(base_url: str, part_index: int) -> str:
    cleaned = re.sub(r"([?&])p=\d+(&?)", lambda m: m.group(1) if m.group(2) else "", base_url)
    cleaned = cleaned.rstrip("?&")
    sep = "&" if "?" in cleaned else "?"
    return f"{cleaned}{sep}p={part_index}"


def download_subtitles(
    yt_dlp: str,
    url: str,
    cookie_args: list[str],
    proxy_args: list[str],
    out_dir: Path,
    info: dict | None = None,
    max_parts: int = 1,
) -> list[Path]:
    sub_dir = out_dir / "subs"
    sub_dir.mkdir(parents=True, exist_ok=True)

    entries = (info or {}).get("entries") or []
    if entries and max_parts != 1:
        total = len(entries)
        target_parts = total if max_parts <= 0 else min(total, max_parts)
        print(f"\n=== 多 P 增量拉取字幕（共 {total} 集，本次目标前 {target_parts} 集，已存在自动跳过） ===")
        for part_idx in range(1, target_parts + 1):
            cached = [
                p
                for p in sub_dir.glob(f"*_p{part_idx}.*")
                if p.suffix.lower() in {".srt", ".vtt", ".json"} and p.stat().st_size > 0
            ]
            if cached:
                print(f"  [skip cached] P{part_idx}: {cached[0].name}")
                continue
            part_url = _build_part_url(url, part_idx)
            cmd = [
                yt_dlp,
                "--skip-download",
                "--write-subs",
                "--write-auto-subs",
                "--sub-langs",
                "all,-danmaku",
                "--sub-format",
                "srt/vtt/best",
                "--no-playlist",
                *proxy_args,
                *cookie_args,
                "-o",
                str(sub_dir / "%(id)s.%(ext)s"),
                part_url,
            ]
            run_cmd(cmd, check=False)
    else:
        cmd = [
            yt_dlp,
            "--skip-download",
            "--write-subs",
            "--write-auto-subs",
            "--sub-langs",
            "all,-danmaku",
            "--sub-format",
            "srt/vtt/best",
            "--no-playlist",
            *proxy_args,
            *cookie_args,
            "-o",
            str(sub_dir / "%(id)s.%(ext)s"),
            url,
        ]
        run_cmd(cmd, check=False)

    files = sorted(sub_dir.glob("*"))
    print(f"\n=== 字幕文件 ({len(files)} 个) ===")
    for f in files:
        print(f"  - {f.name} ({f.stat().st_size} bytes)")
    return files


def extract_slides(
    yt_dlp: str,
    url: str,
    cookie_args: list[str],
    out_dir: Path,
    scene_threshold: float,
    max_duration: int | None,
) -> list[Path]:
    video_path = out_dir / "lowres.mp4"
    slides_dir = out_dir / "slides"
    slides_dir.mkdir(parents=True, exist_ok=True)

    # 下载低清视频流（<=480p），省带宽和空间
    dl_cmd = [
        yt_dlp,
        "--no-playlist",
        "-f",
        "bv*[height<=480][ext=mp4]/bv*[height<=480]/worst[ext=mp4]/worst",
        *cookie_args,
        "-o",
        str(video_path),
        url,
    ]
    if max_duration:
        dl_cmd.extend(["--download-sections", f"*0-{max_duration}"])
    run_cmd(dl_cmd)

    # ffmpeg 场景切换抽帧，同时用 showinfo 记录每帧时间戳
    vf = f"select='gt(scene,{scene_threshold})',showinfo"
    ff_cmd = [
        "ffmpeg",
        "-y",
        "-i",
        str(video_path),
        "-vf",
        vf,
        "-vsync",
        "vfr",
        str(slides_dir / "slide_%04d.jpg"),
    ]
    proc = run_cmd(ff_cmd)

    # 解析每张关键帧的时间戳
    timestamps = [
        float(m.group(1))
        for m in re.finditer(r"pts_time:([0-9.]+)", proc.stderr)
    ]
    frames = sorted(slides_dir.glob("slide_*.jpg"))
    index = [
        {"file": f.name, "time_sec": round(ts, 2)}
        for f, ts in zip(frames, timestamps)
    ]
    index_path = slides_dir / "slides_index.json"
    index_path.write_text(json.dumps(index, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"\n=== 翻页关键帧 ({len(frames)} 张, threshold={scene_threshold}) ===")
    for item in index[:10]:
        t = int(item["time_sec"])
        print(f"  - {item['file']} @ {t // 60:02d}:{t % 60:02d}")
    if len(index) > 10:
        print(f"  ... 共 {len(index)} 张，详见 {index_path}")
    return frames


def whisper_fallback_transcribe(
    yt_dlp: str, url: str, cookie_args: list[str], proxy_args: list[str], out_dir: Path
) -> Path | None:
    audio_dir = out_dir / "audio"
    sub_dir = out_dir / "subs"
    audio_dir.mkdir(parents=True, exist_ok=True)
    sub_dir.mkdir(parents=True, exist_ok=True)

    bvid_match = re.search(r"(BV[0-9A-Za-z]{10})", url)
    bvid = bvid_match.group(1) if bvid_match else "video"
    part_match = re.search(r"[?&]p=(\d+)", url)
    part_idx = int(part_match.group(1)) if part_match else 1

    audio_path = audio_dir / f"{bvid}_p{part_idx}.m4a"
    if not audio_path.exists() or audio_path.stat().st_size == 0:
        dl_cmd = [
            yt_dlp,
            "--no-playlist",
            "-f",
            "ba[ext=m4a]/ba/worst",
            *proxy_args,
            *cookie_args,
            "-o",
            str(audio_path),
            url,
        ]
        run_cmd(dl_cmd)

    out_json = sub_dir / f"{bvid}_p{part_idx}.whisper.json"
    transcribe_script = Path(__file__).with_name("transcribe_local.py")
    tr_cmd = [sys.executable, str(transcribe_script), str(audio_path), "--out", str(out_json)]
    run_cmd(tr_cmd)
    return out_json if out_json.exists() else None


def main() -> None:
    parser = argparse.ArgumentParser(description="验证 B站 课程视频元数据、字幕与翻页抽帧")
    parser.add_argument("url", help="B站视频链接（如 https://www.bilibili.com/video/BVxxxx）")
    parser.add_argument("--browser", choices=["edge", "chrome", "firefox"], help="从浏览器读取登录 Cookie")
    parser.add_argument("--cookies", help="Netscape 格式的 cookies.txt 路径")
    parser.add_argument("--extract-slides", action="store_true", help="同时验证低清视频下载与翻页抽帧")
    parser.add_argument("--scene-threshold", type=float, default=0.25, help="ffmpeg 场景变化阈值（默认 0.25）")
    parser.add_argument("--max-duration", type=int, default=300, help="抽帧验证最多下载前 N 秒（默认 300s，0 表示全片）")
    parser.add_argument("--out", default="data/verify", help="输出目录")
    parser.add_argument("--max-parts", type=int, default=1, help="多 P 课程最多拉取前 N 集（0 表示全部分 P，已下载自动跳过）")
    parser.add_argument("--whisper-only", action="store_true", help="跳过字幕抓取，直接下载音频并调用本地 Whisper 转写")
    parser.add_argument("--use-proxy", action="store_true", help="强制走系统代理（默认对 bilibili.com 直连）")
    args = parser.parse_args()

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    venv_ytdlp = Path(sys.executable).parent / "yt-dlp.exe"
    yt_dlp = str(venv_ytdlp) if venv_ytdlp.exists() else "yt-dlp"
    cookie_args = build_cookie_args(args.browser, args.cookies)
    proxy_args = [] if args.use_proxy else ["--proxy", ""]

    if args.whisper_only:
        whisper_fallback_transcribe(yt_dlp, args.url, cookie_args, proxy_args, out_dir)
        return

    info = inspect_metadata(yt_dlp, args.url, cookie_args, proxy_args, out_dir)
    download_subtitles(yt_dlp, args.url, cookie_args, proxy_args, out_dir, info=info, max_parts=args.max_parts)

    if args.extract_slides:
        max_dur = args.max_duration if args.max_duration > 0 else None
        extract_slides(yt_dlp, args.url, cookie_args, out_dir, args.scene_threshold, max_dur)


if __name__ == "__main__":
    main()
