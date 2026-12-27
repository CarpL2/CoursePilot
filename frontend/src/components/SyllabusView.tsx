import { useState, useEffect, useCallback } from 'react'
import { Upload, Play, Trash2, Loader2 } from 'lucide-react'
import { api, formatClock, formatDuration, type AlignmentReport, type AlignedTopicView } from '../api'

interface SyllabusViewProps {
  bvid: string
  courseTitle: string
}

const DEFAULT_SYLLABUS = `# 期末考纲
- Vibe Coding 与 SDD：掌握规范驱动编程的核心区别与优势
- AI 编程工具链：Codex 与 Claude Code 在实战中的定位
- Raft 一致性算法：领导者选举与日志复制`

export function SyllabusView({ bvid, courseTitle }: SyllabusViewProps) {
  const [syllabusText, setSyllabusText] = useState(DEFAULT_SYLLABUS)
  const [savedItemCount, setSavedItemCount] = useState(0)
  const [filter, setFilter] = useState<'all' | 'must_watch' | 'optional' | 'not_covered'>('all')
  const [hoveredId, setHoveredId] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  const [statusNote, setStatusNote] = useState('')
  const [report, setReport] = useState<AlignmentReport | null>(null)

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
    setStatusNote('正在保存考纲并检索对齐课程片段...')
    try {
      await api.clearSyllabus(bvid)
      const saved = await api.importSyllabusText(bvid, courseTitle, syllabusText)
      setSavedItemCount(saved.length)
      const res = await api.alignSyllabus(bvid)
      setReport(res)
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
    setStatusNote(`正在解析 ${file.name} 并执行考点对齐...`)
    try {
      await api.clearSyllabus(bvid)
      const items = await api.importSyllabusPdf(bvid, courseTitle, file)
      setSavedItemCount(items.length)
      const res = await api.alignSyllabus(bvid)
      setReport(res)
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
      setStatusNote('已清空旧考纲')
    } finally {
      setBusy(false)
    }
  }

  const filteredItems: AlignedTopicView[] = (report?.items ?? []).filter((it) =>
    filter === 'all' ? true : it.verdict === filter,
  )

  const totalSec = report?.courseTotalDurationSec ?? 0
  const timelineSegments = (report?.items ?? []).filter(
    (it) => it.matchedEvidence && (it.verdict === 'must_watch' || it.verdict === 'optional'),
  )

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
            {busy ? '正在对齐课程片段...' : '保存并对齐课程'}
          </button>

          {statusNote && <p className="mt-2.5 text-[12px] leading-relaxed text-[#1E40AF]">{statusNote}</p>}
        </div>
      </section>

      {/* Right Pane: Timeline Scrubber & Aligned Exam Map (Fills remaining width) */}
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
                <span>课程时间轴（高光区间为考纲命中片段，点击直达对应秒数）</span>
                <span className="tabular font-mono">00:00 — {formatClock(totalSec)}</span>
              </div>
              <div className="relative h-9 w-full overflow-hidden rounded border border-[#E5E7EB] bg-[#F7F8FA]">
                {totalSec > 0 &&
                  timelineSegments.map((seg) => {
                    const ev = seg.matchedEvidence!
                    const leftPct = Math.min(96, Math.max(0, (ev.startSec / totalSec) * 100))
                    const widthPct = Math.max(2.5, ((ev.endSec - ev.startSec) / totalSec) * 100)
                    const isHovered = hoveredId === seg.syllabusItemId
                    return (
                      <a
                        key={seg.syllabusItemId}
                        href={ev.jumpUrl}
                        target="_blank"
                        rel="noreferrer"
                        onMouseEnter={() => setHoveredId(seg.syllabusItemId)}
                        onMouseLeave={() => setHoveredId(null)}
                        title={`${seg.topic} (P${ev.partIndex} ${formatClock(ev.startSec)}-${formatClock(ev.endSec)})`}
                        style={{ left: `${leftPct}%`, width: `${Math.min(100 - leftPct, widthPct)}%` }}
                        className={`absolute top-0 bottom-0 block border-x transition-colors ${
                          seg.verdict === 'must_watch'
                            ? isHovered
                              ? 'border-[#1E40AF] bg-[#FDE047]'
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
                return (
                  <div
                    key={it.syllabusItemId}
                    onMouseEnter={() => setHoveredId(it.syllabusItemId)}
                    onMouseLeave={() => setHoveredId(null)}
                    className={`flex flex-wrap items-start justify-between gap-4 py-4 transition-colors ${
                      isHovered ? '-mx-3 rounded bg-[#F9FAFB] px-3' : ''
                    }`}
                  >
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

                    <div className="shrink-0">
                      {it.matchedEvidence ? (
                        <a
                          href={it.matchedEvidence.jumpUrl}
                          target="_blank"
                          rel="noreferrer"
                          className="tabular inline-flex items-center gap-1.5 rounded border border-[#D1D5DB] bg-white px-2.5 py-1 font-mono text-[12px] font-medium text-[#1E40AF] hover:border-[#1E40AF] hover:bg-[#EFF6FF]"
                        >
                          <Play className="h-3 w-3 fill-current" />
                          P{it.matchedEvidence.partIndex} {formatClock(it.matchedEvidence.startSec)}
                        </a>
                      ) : (
                        <span className="text-[12px] text-[#9CA3AF]">本课未讲解</span>
                      )}
                    </div>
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
