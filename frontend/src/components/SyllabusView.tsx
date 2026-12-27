import { useState } from 'react'
import { Upload, Play, Trash2, Loader2, ChevronDown, ChevronUp } from 'lucide-react'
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
  const [editorOpen, setEditorOpen] = useState(true)
  const [filter, setFilter] = useState<'all' | 'must_watch' | 'optional' | 'not_covered'>('all')
  const [hoveredId, setHoveredId] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  const [statusNote, setStatusNote] = useState('')
  const [report, setReport] = useState<AlignmentReport | null>(null)

  const handleSaveText = async () => {
    setBusy(true)
    setStatusNote('')
    try {
      const items = await api.importSyllabusText(bvid, courseTitle, syllabusText)
      setStatusNote(`已保存 ${items.length} 条考点`)
    } catch (err) {
      setStatusNote(err instanceof Error ? err.message : '保存失败')
    } finally {
      setBusy(false)
    }
  }

  const handleUploadPdf = async (file: File | null) => {
    if (!file) return
    setBusy(true)
    setStatusNote('')
    try {
      const items = await api.importSyllabusPdf(bvid, courseTitle, file)
      setStatusNote(`已从 ${file.name} 提取 ${items.length} 条考点`)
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
      setStatusNote('已清空当前课程的旧考纲')
    } finally {
      setBusy(false)
    }
  }

  const handleAlign = async () => {
    setBusy(true)
    setStatusNote('正在检索课程片段并判定考点覆盖情况...')
    try {
      const res = await api.alignSyllabus(bvid)
      setReport(res)
      setEditorOpen(false)
      setStatusNote('')
    } catch (err) {
      setStatusNote(err instanceof Error ? err.message : '对齐失败，请确认课程与考纲均已导入')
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
    <div className="mx-auto max-w-4xl px-8 py-7">
      {/* Collapsible Syllabus Editor */}
      <div className="border-b border-[#E5E7EB] pb-6">
        <div className="flex items-center justify-between">
          <div>
            <h2 className="text-[15px] font-semibold text-[#111827]">考纲输入</h2>
            <p className="mt-0.5 text-[12.5px] text-[#6B7280]">
              粘贴 Markdown / 文本考纲，或直接上传老师 PDF 讲义（自动保留页码）
            </p>
          </div>
          <button
            type="button"
            onClick={() => setEditorOpen((v) => !v)}
            className="flex cursor-pointer items-center gap-1 text-[12.5px] font-medium text-[#4B5563] hover:text-[#111827]"
          >
            {editorOpen ? '收起输入区' : '展开编辑考纲'}
            {editorOpen ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
          </button>
        </div>

        {editorOpen && (
          <div className="mt-4 space-y-3">
            <textarea
              value={syllabusText}
              onChange={(e) => setSyllabusText(e.target.value)}
              rows={5}
              className="w-full rounded-md border border-[#D1D5DB] bg-[#FAFAFB] px-3.5 py-2.5 text-[13px] leading-relaxed text-[#111827] focus:border-[#1E40AF] focus:bg-white focus:outline-none"
            />
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  disabled={busy}
                  onClick={handleSaveText}
                  className="cursor-pointer rounded-md border border-[#D1D5DB] bg-white px-3.5 py-1.5 text-[12.5px] font-medium text-[#111827] hover:bg-[#F9FAFB] disabled:opacity-50"
                >
                  保存文本考纲
                </button>
                <label className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border border-[#D1D5DB] bg-white px-3.5 py-1.5 text-[12.5px] font-medium text-[#111827] hover:bg-[#F9FAFB]">
                  <Upload className="h-3.5 w-3.5 text-[#4B5563]" />
                  上传 PDF 考纲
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
                  className="inline-flex cursor-pointer items-center gap-1 rounded-md px-2.5 py-1.5 text-[12.5px] text-[#6B7280] hover:bg-[#F3F4F6] hover:text-[#B91C1C]"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  清空旧考纲
                </button>
              </div>

              <button
                type="button"
                disabled={busy}
                onClick={handleAlign}
                className="inline-flex cursor-pointer items-center gap-1.5 rounded-md bg-[#1E40AF] px-4 py-1.5 text-[12.5px] font-medium text-white hover:bg-[#1E3A8A] disabled:opacity-60"
              >
                {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                开始考点对齐
              </button>
            </div>
          </div>
        )}

        {statusNote && <p className="mt-3 text-[12.5px] text-[#1E40AF]">{statusNote}</p>}
      </div>

      {/* Signature Visual: Interactive Course Timeline Scrubber */}
      {report ? (
        <div className="pt-6">
          <div className="flex flex-wrap items-baseline justify-between gap-4">
            <div className="flex items-baseline gap-6">
              <div>
                <div className="text-[12px] text-[#6B7280]">压缩后必看</div>
                <div className="tabular mt-0.5 text-[24px] font-semibold tracking-tight text-[#111827]">
                  {formatDuration(report.mustWatchDurationSec)}
                  <span className="ml-2 text-[13px] font-normal text-[#6B7280]">
                    / 原课 {formatDuration(report.courseTotalDurationSec)}
                  </span>
                </div>
              </div>
              <div className="border-l border-[#E5E7EB] pl-6">
                <div className="text-[12px] text-[#6B7280]">预计节省时长</div>
                <div className="tabular mt-0.5 text-[24px] font-semibold tracking-tight text-[#1E40AF]">
                  {report.savedPercent}%
                </div>
              </div>
            </div>

            {!editorOpen && (
              <button
                type="button"
                disabled={busy}
                onClick={handleAlign}
                className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border border-[#D1D5DB] px-3 py-1.5 text-[12.5px] font-medium text-[#111827] hover:bg-[#F9FAFB]"
              >
                {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                重新对齐
              </button>
            )}
          </div>

          {/* Interactive Video Timeline Scrubber */}
          <div className="mt-5">
            <div className="mb-1.5 flex items-center justify-between text-[11.5px] text-[#6B7280]">
              <span>课程时间轴（荧光高光为考纲命中区间，点击直达对应秒数）</span>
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

          {/* Filter Strip */}
          <div className="mt-7 flex items-center justify-between border-b border-[#E5E7EB] pb-2.5">
            <div className="flex items-center gap-5 text-[13px]">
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
                  className={`cursor-pointer pb-2.5 -mb-[11px] border-b-2 font-medium transition-colors ${
                    filter === key
                      ? 'border-[#111827] text-[#111827]'
                      : 'border-transparent text-[#6B7280] hover:text-[#111827]'
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>
          </div>

          {/* Flat Hairline Table */}
          <div className="divide-y divide-[#E5E7EB]">
            {filteredItems.map((it) => {
              const isHovered = hoveredId === it.syllabusItemId
              return (
                <div
                  key={it.syllabusItemId}
                  onMouseEnter={() => setHoveredId(it.syllabusItemId)}
                  onMouseLeave={() => setHoveredId(null)}
                  className={`flex flex-wrap items-start justify-between gap-4 py-4 transition-colors ${
                    isHovered ? 'bg-[#F9FAFB] -mx-3 px-3 rounded' : ''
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
        <div className="py-14 text-center text-[13px] text-[#6B7280]">
          保存考纲并点击「开始考点对齐」，这里会生成可视化课程砍时长时间轴与逐条必看片段。
        </div>
      )}
    </div>
  )
}
