import { useState, useEffect, useCallback } from 'react'
import { Upload, Play, Trash2, Loader2, GitBranch, BookOpen } from 'lucide-react'
import {
  api,
  formatClock,
  formatDuration,
  type AlignmentReport,
  type AlignedTopicView,
  type PrereqTraceResult,
} from '../api'
import type { VideoClip } from './VideoDockPlayer'

interface SyllabusViewProps {
  bvid: string
  courseTitle: string
  onPlayClip: (clip: VideoClip) => void
}

const DEFAULT_SYLLABUS = `# 期末考纲
- Vibe Coding 与 SDD：掌握规范驱动编程的核心区别与优势
- AI 编程工具链：Codex 与 Claude Code 在实战中的定位
- Raft 一致性算法：领导者选举与日志复制`

export function SyllabusView({ bvid, courseTitle, onPlayClip }: SyllabusViewProps) {
  const [syllabusText, setSyllabusText] = useState(DEFAULT_SYLLABUS)
  const [savedItemCount, setSavedItemCount] = useState(0)
  const [filter, setFilter] = useState<'all' | 'must_watch' | 'optional' | 'not_covered'>('all')
  const [hoveredId, setHoveredId] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  const [statusNote, setStatusNote] = useState('')
  const [report, setReport] = useState<AlignmentReport | null>(null)

  const [prereqLoadingId, setPrereqLoadingId] = useState<number | null>(null)
  const [prereqMap, setPrereqMap] = useState<Record<number, PrereqTraceResult>>({})

  const loadState = useCallback(async () => {
    try {
      const st = await api.getSyllabusState(bvid)
      setSavedItemCount(st.items.length)
      if (st.items.length > 0) {
        const reconstructed = st.items
          .map((it) => (it.detail && it.detail !== it.topic ? `- ${it.topic}：${it.detail}` : `- ${it.topic}`))
          .join('\n')
        setSyllabusText(reconstructed)
      }
      setReport(st.lastReport)
      setPrereqMap({})
    } catch {
      // ignore if course not yet created
    }
  }, [bvid])

  useEffect(() => {
    loadState()
  }, [loadState])

  const handleSaveAndAlign = async () => {
    if (!syllabusText.trim()) return
    setBusy(true)
    setStatusNote('正在保存考纲并并发检索对齐课程（概念段 + 例题段）...')
    try {
      await api.clearSyllabus(bvid)
      const saved = await api.importSyllabusText(bvid, courseTitle, syllabusText)
      setSavedItemCount(saved.length)
      const res = await api.alignSyllabus(bvid)
      setReport(res)
      setPrereqMap({})
      setStatusNote('')
    } catch (err) {
      setStatusNote(err instanceof Error ? err.message : '对齐失败，请确认当前课程已完成字幕导入')
    } finally {
      setBusy(false)
    }
  }

  const handleUploadPdf = async (file: File | null) => {
    if (!file) return
    setBusy(true)
    setStatusNote(`正在解析 ${file.name} 并并发执行考点对齐...`)
    try {
      await api.clearSyllabus(bvid)
      const items = await api.importSyllabusPdf(bvid, courseTitle, file)
      setSavedItemCount(items.length)
      const res = await api.alignSyllabus(bvid)
      setReport(res)
      setPrereqMap({})
      setStatusNote(`已从 ${file.name} 解析 ${items.length} 条考点并完成对齐`)
      await loadState()
    } catch (err) {
      setStatusNote(err instanceof Error ? err.message : 'PDF 解析失败')
    } finally {
      setBusy(false)
    }
  }

  const handleClear = async () => {
    setBusy(true)
    try {
      await api.clearSyllabus(bvid)
      setReport(null)
      setSavedItemCount(0)
      setPrereqMap({})
      setStatusNote('已清空旧考纲')
    } finally {
      setBusy(false)
    }
  }

  const handleTracePrereq = async (topicItem: AlignedTopicView) => {
    const primaryEv = topicItem.matchedSegments?.[0]?.evidence ?? topicItem.matchedEvidence
    if (!primaryEv) return
    if (prereqMap[topicItem.syllabusItemId]) {
      setPrereqMap((prev) => {
        const next = { ...prev }
        delete next[topicItem.syllabusItemId]
        return next
      })
      return
    }
    setPrereqLoadingId(topicItem.syllabusItemId)
    try {
      const res = await api.tracePrerequisites(bvid, primaryEv.chunkId)
      setPrereqMap((prev) => ({ ...prev, [topicItem.syllabusItemId]: res }))
    } catch {
      // ignore error quietly
    } finally {
      setPrereqLoadingId(null)
    }
  }

  const filteredItems: AlignedTopicView[] = (report?.items ?? []).filter((it) =>
    filter === 'all' ? true : it.verdict === filter,
  )

  const totalSec = report?.courseTotalDurationSec ?? 0
  const timelineBlocks = (report?.items ?? []).flatMap((it) => {
    if (it.verdict !== 'must_watch' && it.verdict !== 'optional') return []
    const segs = it.matchedSegments && it.matchedSegments.length > 0
      ? it.matchedSegments
      : it.matchedEvidence
        ? [{ role: 'concept' as const, evidence: it.matchedEvidence }]
        : []
    return segs.map((s) => ({
      key: `${it.syllabusItemId}-${s.evidence.chunkId}`,
      syllabusItemId: it.syllabusItemId,
      topic: it.topic,
      verdict: it.verdict,
      role: s.role,
      ev: s.evidence,
    }))
  })

  return (
    <div className="flex h-full flex-col lg:flex-row">
      {/* Middle Pane: Syllabus Source Editor (Fixed 360px on desktop) */}
      <section className="flex w-full shrink-0 flex-col border-b border-[#E5E7EB] bg-[#FAFAFB] lg:w-[360px] lg:border-r lg:border-b-0">
        <div className="flex items-center justify-between border-b border-[#E5E7EB] px-5 py-3.5">
          <div className="flex items-center gap-2">
            <h2 className="text-[13.5px] font-semibold text-[#111827]">考纲清单</h2>
            {savedItemCount > 0 && (
              <span className="tabular font-mono text-[11.5px] text-[#6B7280]">{savedItemCount} 条</span>
            )}
          </div>
          <div className="flex items-center gap-1">
            <label className="inline-flex cursor-pointer items-center gap-1 rounded px-2 py-1 text-[12px] font-medium text-[#374151] hover:bg-[#ECEEF2]">
              <Upload className="h-3.5 w-3.5" />
              上传 PDF
              <input
                type="file"
                accept=".pdf"
                className="hidden"
                onChange={(e) => handleUploadPdf(e.target.files?.[0] ?? null)}
              />
            </label>
            <button
              type="button"
              disabled={busy}
              onClick={handleClear}
              title="清空当前课程考纲"
              className="cursor-pointer rounded p-1.5 text-[#6B7280] hover:bg-[#ECEEF2] hover:text-[#B91C1C]"
            >
              <Trash2 className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>

        <div className="flex flex-1 flex-col p-5">
          <p className="mb-2.5 text-[12px] text-[#6B7280]">每行一条考点（支持 Markdown 列表或上传老师 PDF 讲义）</p>
          <textarea
            value={syllabusText}
            onChange={(e) => setSyllabusText(e.target.value)}
            className="min-h-[240px] flex-1 resize-none rounded-md border border-[#D1D5DB] bg-white px-3.5 py-3 text-[13px] leading-relaxed text-[#111827] focus:border-[#1E40AF] focus:outline-none"
          />

          <button
            type="button"
            disabled={busy || !syllabusText.trim()}
            onClick={handleSaveAndAlign}
            className="mt-3.5 flex w-full cursor-pointer items-center justify-center gap-1.5 rounded-md bg-[#1E40AF] px-4 py-2.5 text-[13px] font-medium text-white hover:bg-[#1E3A8A] disabled:opacity-60"
          >
            {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            {busy ? '正在并发对齐课程...' : '保存并对齐课程'}
          </button>

          {statusNote && <p className="mt-2.5 text-[12px] leading-relaxed text-[#1E40AF]">{statusNote}</p>}
        </div>
      </section>

      {/* Right Pane: Timeline Scrubber & Aligned Exam Map */}
      <section className="min-w-0 flex-1 overflow-y-auto bg-white px-8 py-6">
        {report ? (
          <div className="max-w-4xl">
            {/* Compression Summary Strip */}
            <div className="flex flex-wrap items-baseline gap-x-8 gap-y-3 border-b border-[#E5E7EB] pb-5">
              <div>
                <div className="text-[12px] text-[#6B7280]">压缩后必看时长</div>
                <div className="tabular mt-0.5 text-[24px] font-semibold tracking-tight text-[#111827]">
                  {formatDuration(report.mustWatchDurationSec)}
                  <span className="ml-2 text-[13px] font-normal text-[#6B7280]">
                    / 原课 {formatDuration(report.courseTotalDurationSec)}
                  </span>
                </div>
              </div>
              <div className="border-l border-[#E5E7EB] pl-7">
                <div className="text-[12px] text-[#6B7280]">预计节省时间</div>
                <div className="tabular mt-0.5 text-[24px] font-semibold tracking-tight text-[#1E40AF]">
                  {report.savedPercent}%
                </div>
              </div>
              <div className="border-l border-[#E5E7EB] pl-7">
                <div className="text-[12px] text-[#6B7280]">考点覆盖</div>
                <div className="tabular mt-0.5 text-[15px] font-medium text-[#111827]">
                  必看 {report.mustWatchCount} / 选看 {report.optionalCount} / 未覆盖 {report.notCoveredCount}
                </div>
              </div>
            </div>

            {/* Interactive Video Timeline Scrubber */}
            <div className="mt-5">
              <div className="mb-1.5 flex items-center justify-between text-[12px] text-[#6B7280]">
                <span>课程时间轴（高光区间为考纲命中的概念 / 例题片段，点击直达对应秒数）</span>
                <span className="tabular font-mono">00:00 — {formatClock(totalSec)}</span>
              </div>
              <div className="relative h-9 w-full overflow-hidden rounded border border-[#E5E7EB] bg-[#F7F8FA]">
                {totalSec > 0 &&
                  timelineBlocks.map((seg) => {
                    const leftPct = Math.min(96, Math.max(0, (seg.ev.startSec / totalSec) * 100))
                    const widthPct = Math.max(2.5, ((seg.ev.endSec - seg.ev.startSec) / totalSec) * 100)
                    const isHovered = hoveredId === seg.syllabusItemId
                    return (
                      <button
                        key={seg.key}
                        type="button"
                        onClick={() =>
                          onPlayClip({
                            bvid: seg.ev.bvid || bvid,
                            partIndex: seg.ev.partIndex,
                            startSec: seg.ev.startSec,
                            endSec: seg.ev.endSec,
                            title: seg.topic,
                            subtitle: `${seg.role === 'example' ? '例题演练' : '概念讲解'} · ${seg.ev.videoTitle}`,
                            transcript: seg.ev.childText,
                            jumpUrl: seg.ev.jumpUrl,
                          })
                        }
                        onMouseEnter={() => setHoveredId(seg.syllabusItemId)}
                        onMouseLeave={() => setHoveredId(null)}
                        title={`${seg.topic} [${seg.role === 'example' ? '例题' : '概念'}] (P${seg.ev.partIndex} ${formatClock(seg.ev.startSec)}-${formatClock(seg.ev.endSec)})`}
                        style={{ left: `${leftPct}%`, width: `${Math.min(100 - leftPct, widthPct)}%` }}
                        className={`absolute top-0 bottom-0 block cursor-pointer border-x transition-colors ${
                          seg.verdict === 'must_watch'
                            ? isHovered
                              ? 'border-[#1E40AF] bg-[#FDE047]'
                              : seg.role === 'example'
                                ? 'border-[#1E40AF] bg-[#DBEAFE]'
                                : 'border-[#1E40AF]/60 bg-[#FEF08A]'
                            : 'border-[#9CA3AF] bg-[#E5E7EB]'
                        }`}
                      />
                    )
                  })}
              </div>
            </div>

            {/* Filter Tabs */}
            <div className="mt-6 flex items-center gap-6 border-b border-[#E5E7EB] text-[13px]">
              {(
                [
                  ['all', `全部 ${report.totalTopics}`],
                  ['must_watch', `必看 ${report.mustWatchCount}`],
                  ['optional', `选看 ${report.optionalCount}`],
                  ['not_covered', `未覆盖 ${report.notCoveredCount}`],
                ] as const
              ).map(([key, label]) => (
                <button
                  key={key}
                  type="button"
                  onClick={() => setFilter(key)}
                  className={`-mb-px cursor-pointer border-b-2 pb-2.5 font-medium transition-colors ${
                    filter === key
                      ? 'border-[#111827] text-[#111827]'
                      : 'border-transparent text-[#6B7280] hover:text-[#111827]'
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>

            {/* Flat Hairline Result List */}
            <div className="divide-y divide-[#E5E7EB]">
              {filteredItems.map((it) => {
                const isHovered = hoveredId === it.syllabusItemId
                const segments =
                  it.matchedSegments && it.matchedSegments.length > 0
                    ? it.matchedSegments
                    : it.matchedEvidence
                      ? [{ role: 'concept' as const, evidence: it.matchedEvidence }]
                      : []
                const prereqRes = prereqMap[it.syllabusItemId]
                const isTracing = prereqLoadingId === it.syllabusItemId

                return (
                  <div
                    key={it.syllabusItemId}
                    onMouseEnter={() => setHoveredId(it.syllabusItemId)}
                    onMouseLeave={() => setHoveredId(null)}
                    className={`py-4 transition-colors ${isHovered ? '-mx-3 rounded bg-[#F9FAFB] px-3' : ''}`}
                  >
                    <div className="flex flex-wrap items-start justify-between gap-4">
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2.5">
                          <span
                            className={`inline-block h-2 w-2 shrink-0 rounded-full ${
                              it.verdict === 'must_watch'
                                ? 'bg-[#15803D]'
                                : it.verdict === 'optional'
                                  ? 'bg-[#D97706]'
                                  : 'bg-[#D1D5DB]'
                            }`}
                          />
                          <span className="text-[14px] font-medium text-[#111827]">{it.topic}</span>
                          {it.pageRef && <span className="text-[12px] text-[#9CA3AF]">{it.pageRef}</span>}
                        </div>
                        <p className="mt-1 pl-4.5 text-[13px] text-[#4B5563]">{it.reason}</p>
                      </div>

                      <div className="flex shrink-0 flex-wrap items-center gap-2">
                        {segments.length > 0 ? (
                          <>
                            {segments.map((seg) => (
                              <button
                                key={`${it.syllabusItemId}-${seg.evidence.chunkId}`}
                                type="button"
                                onClick={() =>
                                  onPlayClip({
                                    bvid: seg.evidence.bvid || bvid,
                                    partIndex: seg.evidence.partIndex,
                                    startSec: seg.evidence.startSec,
                                    endSec: seg.evidence.endSec,
                                    title: it.topic,
                                    subtitle: `${seg.role === 'example' ? '例题演练' : '概念讲解'} · ${seg.evidence.videoTitle}`,
                                    transcript: seg.evidence.childText,
                                    jumpUrl: seg.evidence.jumpUrl,
                                  })
                                }
                                title={seg.evidence.childText}
                                className={`tabular inline-flex cursor-pointer items-center gap-1.5 rounded border px-2.5 py-1 font-mono text-[12px] font-medium transition-colors ${
                                  seg.role === 'example'
                                    ? 'border-[#BFDBFE] bg-[#EFF6FF] text-[#1E40AF] hover:border-[#1E40AF]'
                                    : 'border-[#D1D5DB] bg-white text-[#1E40AF] hover:border-[#1E40AF] hover:bg-[#EFF6FF]'
                                }`}
                              >
                                <Play className="h-3 w-3 fill-current" />
                                <span className="font-sans text-[11px]">
                                  {seg.role === 'example' ? '例题' : '概念'}
                                </span>
                                <span>
                                  P{seg.evidence.partIndex} {formatClock(seg.evidence.startSec)}
                                </span>
                              </button>
                            ))}
                            <button
                              type="button"
                              disabled={isTracing}
                              onClick={() => handleTracePrereq(it)}
                              title="看不懂这段？分析当前片段字幕原文并追溯前序分 P 定义"
                              className={`inline-flex cursor-pointer items-center gap-1 rounded border px-2 py-1 text-[11.5px] transition-colors ${
                                prereqRes
                                  ? 'border-[#1E40AF] bg-[#EFF6FF] text-[#1E40AF]'
                                  : 'border-[#E5E7EB] bg-white text-[#6B7280] hover:border-[#9CA3AF] hover:text-[#111827]'
                              }`}
                            >
                              {isTracing ? (
                                <Loader2 className="h-3 w-3 animate-spin" />
                              ) : (
                                <GitBranch className="h-3 w-3" />
                              )}
                              {prereqRes ? '收起前置' : '查前置'}
                            </button>
                          </>
                        ) : (
                          <span className="text-[12px] text-[#9CA3AF]">本课未讲解</span>
                        )}
                      </div>
                    </div>

                    {/* On-demand Prerequisite Trace Drawer */}
                    {prereqRes && (
                      <div className="mt-3 ml-4.5 rounded-md border border-[#E5E7EB] bg-[#F7F8FA] px-3.5 py-3">
                        <div className="text-[11.5px] font-medium text-[#4B5563]">
                          前置概念追溯（基于 P{prereqRes.currentPartIndex} 字幕原文 · 仅查前序分 P）
                        </div>
                        {prereqRes.prerequisites.length === 0 ? (
                          <p className="mt-1 text-[12.5px] text-[#6B7280]">
                            当前片段内容相对自洽，未检测到明显缺失的前置术语。
                          </p>
                        ) : (
                          <div className="mt-2 space-y-2">
                            {prereqRes.prerequisites.map((p) => (
                              <div
                                key={p.term}
                                className="flex flex-wrap items-start justify-between gap-2 border-t border-[#E5E7EB] pt-2 first:border-t-0 first:pt-0"
                              >
                                <div className="min-w-0 flex-1">
                                  <div className="flex items-center gap-2">
                                    <span className="text-[12.5px] font-semibold text-[#111827]">{p.term}</span>
                                    <span className="rounded bg-white px-1.5 py-0.5 text-[10.5px] text-[#6B7280] ring-1 ring-[#E5E7EB]">
                                      {p.sourceType === 'in_course' ? '课内前序铺垫' : '课外先修速补'}
                                    </span>
                                  </div>
                                  <p className="mt-0.5 text-[12px] leading-relaxed text-[#4B5563]">{p.explanation}</p>
                                </div>
                                {p.evidence ? (
                                  <button
                                    type="button"
                                    onClick={() =>
                                      onPlayClip({
                                        bvid: p.evidence!.bvid || bvid,
                                        partIndex: p.evidence!.partIndex,
                                        startSec: p.evidence!.startSec,
                                        endSec: p.evidence!.endSec,
                                        title: `前置概念：${p.term}`,
                                        subtitle: p.evidence!.videoTitle,
                                        transcript: p.evidence!.childText,
                                        jumpUrl: p.evidence!.jumpUrl,
                                      })
                                    }
                                    className="tabular inline-flex shrink-0 cursor-pointer items-center gap-1 rounded bg-[#FEF08A]/80 px-2 py-0.5 font-mono text-[11.5px] font-medium text-[#111827] hover:bg-[#FEF08A]"
                                  >
                                    <Play className="h-3 w-3 fill-[#1E40AF] text-[#1E40AF]" />
                                    补 P{p.evidence.partIndex} {formatClock(p.evidence.startSec)}
                                  </button>
                                ) : (
                                  <span className="inline-flex shrink-0 items-center gap-1 text-[11px] text-[#9CA3AF]">
                                    <BookOpen className="h-3 w-3" />
                                    文字速补
                                  </span>
                                )}
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          </div>
        ) : (
          <div className="flex h-full max-w-md flex-col justify-center">
            <h3 className="text-[15px] font-semibold text-[#111827]">还没有考点对齐结果</h3>
            <p className="mt-1.5 text-[13px] leading-relaxed text-[#6B7280]">
              在左侧编辑你的考纲或上传老师 PDF 讲义，点击「保存并对齐课程」，这里会生成整门课的可视化砍时长时间轴与精确到秒的必看清单。
            </p>
          </div>
        )}
      </section>
    </div>
  )
}
