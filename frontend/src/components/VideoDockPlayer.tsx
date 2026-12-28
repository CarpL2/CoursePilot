import { X, ExternalLink, RotateCw, Tv } from 'lucide-react'
import { formatClock } from '../api'

export interface VideoClip {
  bvid: string
  partIndex: number
  startSec: number
  endSec?: number
  title: string
  subtitle?: string
  transcript?: string
  jumpUrl: string
  nonce?: number
}

export function parseBilibiliJumpUrl(
  jumpUrl: string,
  fallbackBvid = '',
): { bvid: string; partIndex: number; startSec: number } | null {
  if (!jumpUrl) return null
  const bvMatch = jumpUrl.match(/(BV[0-9A-Za-z]{10})/)
  const bvid = bvMatch ? bvMatch[1] : fallbackBvid
  if (!bvid) return null
  const pMatch = jumpUrl.match(/[?&]p=(\d+)/)
  const tMatch = jumpUrl.match(/[?&]t=(\d+(?:\.\d+)?)/)
  return {
    bvid,
    partIndex: pMatch ? Math.max(1, Number(pMatch[1])) : 1,
    startSec: tMatch ? Math.max(0, Math.floor(Number(tMatch[1]))) : 0,
  }
}

interface VideoDockPlayerProps {
  clip: VideoClip | null
  onClose: () => void
  onReplay: () => void
}

export function VideoDockPlayer({ clip, onClose, onReplay }: VideoDockPlayerProps) {
  if (!clip) return null

  const sec = Math.max(0, Math.floor(clip.startSec || 0))
  const embedUrl = `https://player.bilibili.com/player.html?bvid=${encodeURIComponent(clip.bvid)}&p=${clip.partIndex}&t=${sec}&high_quality=1&danmaku=0&autoplay=1`
  const iframeKey = `${clip.bvid}-${clip.partIndex}-${sec}-${clip.nonce ?? 0}`

  return (
    <aside className="flex w-full shrink-0 flex-col border-t border-[#E5E7EB] bg-white lg:w-[440px] lg:border-t-0 lg:border-l xl:w-[480px]">
      {/* Header */}
      <div className="flex h-12 shrink-0 items-center justify-between border-b border-[#E5E7EB] bg-[#F7F8FA] px-4">
        <div className="flex min-w-0 items-center gap-2">
          <Tv className="h-4 w-4 shrink-0 text-[#1E40AF]" />
          <span className="truncate text-[13px] font-semibold text-[#111827]">{clip.title}</span>
          <span className="tabular shrink-0 rounded bg-[#FEF08A] px-1.5 py-0.5 font-mono text-[11px] font-medium text-[#111827]">
            P{clip.partIndex} {formatClock(sec)}
          </span>
        </div>

        <div className="flex shrink-0 items-center gap-1">
          <button
            type="button"
            onClick={onReplay}
            title="重新定位到该秒数"
            aria-label="重新定位到该秒数"
            className="cursor-pointer rounded p-1 text-[#6B7280] hover:bg-[#ECEEF2] hover:text-[#111827]"
          >
            <RotateCw className="h-3.5 w-3.5" />
          </button>
          <a
            href={clip.jumpUrl}
            target="_blank"
            rel="noreferrer"
            title="在 B 站原页打开（支持 1080P 高清 / 全屏 / 倍速）"
            className="inline-flex items-center gap-1 rounded border border-[#D1D5DB] bg-white px-2 py-0.5 text-[11.5px] font-medium text-[#374151] hover:border-[#1E40AF] hover:text-[#1E40AF]"
          >
            B 站原页
            <ExternalLink className="h-3 w-3" />
          </a>
          <button
            type="button"
            onClick={onClose}
            title="关闭伴学播放器"
            aria-label="关闭伴学播放器"
            className="cursor-pointer rounded p-1 text-[#6B7280] hover:bg-[#ECEEF2] hover:text-[#111827]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      </div>

      {/* 16:9 Official Bilibili Embedded Player */}
      <div className="relative aspect-video w-full shrink-0 bg-[#111827]">
        <iframe
          key={iframeKey}
          src={embedUrl}
          title={`${clip.title} P${clip.partIndex} ${formatClock(sec)}`}
          className="h-full w-full border-0"
          allow="autoplay; fullscreen"
          allowFullScreen
          referrerPolicy="no-referrer"
        />
      </div>

      {/* Notice Strip */}
      <div className="flex items-center justify-between border-b border-[#E5E7EB] bg-[#FAFAFB] px-4 py-2 text-[11.5px] text-[#6B7280]">
        <span className="truncate">
          {clip.subtitle ? clip.subtitle : `${clip.bvid} · 第 ${clip.partIndex} 集`}
        </span>
        {clip.endSec !== undefined && clip.endSec > clip.startSec && (
          <span className="tabular shrink-0 font-mono text-[#4B5563]">
            区间 {formatClock(clip.startSec)} – {formatClock(clip.endSec)}
          </span>
        )}
      </div>

      {/* Synced Transcript / Reference Excerpt */}
      <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
        <div className="flex items-center justify-between">
          <h3 className="text-[12px] font-semibold text-[#374151]">当前片段字幕对照（已术语纠偏）</h3>
          <span className="text-[11px] text-[#9CA3AF]">看小字板书可点右上角去 B 站原页</span>
        </div>
        {clip.transcript ? (
          <p className="mt-2.5 text-[13.5px] leading-[1.75] whitespace-pre-wrap text-[#1F2937]">{clip.transcript}</p>
        ) : (
          <p className="mt-2.5 text-[12.5px] text-[#9CA3AF]">
            当前片段未附带完整字幕摘录，请直接观看上方视频或点击右上角「B 站原页」查看高清画面。
          </p>
        )}
      </div>
    </aside>
  )
}
