import { useState, useRef } from 'react'
import { X, Link2, FileText, CheckCircle2, AlertCircle, Loader2 } from 'lucide-react'
import { api, type IngestJob } from '../api'

interface ImportDrawerProps {
  open: boolean
  defaultBvid: string
  defaultTitle: string
  onClose: () => void
  onImported: (bvid: string, title: string) => void
}

const STEPS: Array<{ key: IngestJob['state']; label: string }> = [
  { key: 'PENDING', label: '排队' },
  { key: 'FETCHING', label: '拉取字幕' },
  { key: 'INDEXING', label: '建索引' },
  { key: 'DONE', label: '完成' },
]

export function ImportDrawer({ open, defaultBvid, defaultTitle, onClose, onImported }: ImportDrawerProps) {
  const [mode, setMode] = useState<'url' | 'srt'>('url')
  const [url, setUrl] = useState(`https://www.bilibili.com/video/${defaultBvid || 'BV1vcSczNEGb'}/`)
  const [courseTitle, setCourseTitle] = useState(defaultTitle || '从 Vibe Coding 到 SDD')
  const [maxParts, setMaxParts] = useState(1)
  const [bvidInput, setBvidInput] = useState(defaultBvid || 'BV1vcSczNEGb')
  const [partIndex, setPartIndex] = useState(1)
  const [videoTitle, setVideoTitle] = useState('P1 Vibe Coding 与 SDD')
  const [srtFile, setSrtFile] = useState<File | null>(null)

  const [busy, setBusy] = useState(false)
  const [job, setJob] = useState<IngestJob | null>(null)
  const [srtNotice, setSrtNotice] = useState<string>('')
  const [error, setError] = useState<string>('')
  const pollRef = useRef<number | null>(null)

  if (!open) return null

  const clearPoll = () => {
    if (pollRef.current !== null) {
      window.clearInterval(pollRef.current)
      pollRef.current = null
    }
  }

  const handleSubmitUrl = async () => {
    clearPoll()
    setError('')
    setBusy(true)
    try {
      const initial = await api.submitBilibiliUrl(url.trim(), courseTitle.trim(), maxParts)
      setJob(initial)
      pollRef.current = window.setInterval(async () => {
        try {
          const cur = await api.getIngestJob(initial.jobId)
          setJob(cur)
          if (cur.state === 'DONE' || cur.state === 'FAILED') {
            clearPoll()
            setBusy(false)
            if (cur.state === 'DONE') {
              onImported(cur.bvid, courseTitle.trim() || cur.bvid)
            }
          }
        } catch (err) {
          clearPoll()
          setBusy(false)
          setError(err instanceof Error ? err.message : '轮询任务状态失败')
        }
      }, 1200)
    } catch (err) {
      setBusy(false)
      setError(err instanceof Error ? err.message : '提交任务失败')
    }
  }

  const handleUploadSrt = async () => {
    if (!srtFile) {
      setError('请先选择一个 .srt 字幕文件')
      return
    }
    setError('')
    setSrtNotice('')
    setBusy(true)
    try {
      const res = await api.uploadSrtFile({
        bvid: bvidInput.trim(),
        courseTitle: courseTitle.trim(),
        partIndex,
        videoTitle: videoTitle.trim(),
        file: srtFile,
      })
      const polishSummary = Object.entries(res.polishReplacements || {})
        .map(([k, v]) => `${k} ×${v}`)
        .join('、')
      setSrtNotice(
        `入库完成：${res.rawSegmentCount} 条字幕切分为 ${res.parentCount} 个章节与 ${res.childCount} 个检索片。` +
          (polishSummary ? ` 术语纠偏：${polishSummary}` : ''),
      )
      onImported(res.bvid, courseTitle.trim() || res.bvid)
    } catch (err) {
      setError(err instanceof Error ? err.message : '字幕上传失败')
    } finally {
      setBusy(false)
    }
  }

  const currentIdx = job ? STEPS.findIndex((s) => s.key === job.state) : -1

  return (
    <div className="fixed inset-0 z-50 flex justify-end bg-black/20" onClick={onClose}>
      <div
        className="flex h-full w-full max-w-md flex-col border-l border-[#E5E7EB] bg-white"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center justify-between border-b border-[#E5E7EB] px-6 py-4">
          <h2 className="text-[15px] font-semibold text-[#111827]">导入课程</h2>
          <button
            type="button"
            onClick={onClose}
            aria-label="关闭导入抽屉"
            className="cursor-pointer rounded p-1 text-[#6B7280] hover:bg-[#F3F4F6] hover:text-[#111827]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="flex border-b border-[#E5E7EB] px-6">
          <button
            type="button"
            onClick={() => {
              setMode('url')
              setError('')
            }}
            className={`mr-6 flex cursor-pointer items-center gap-1.5 border-b-2 py-3 text-[13px] font-medium transition-colors ${
              mode === 'url'
                ? 'border-[#1E40AF] text-[#111827]'
                : 'border-transparent text-[#6B7280] hover:text-[#111827]'
            }`}
          >
            <Link2 className="h-3.5 w-3.5" />
            B 站课程链接
          </button>
          <button
            type="button"
            onClick={() => {
              setMode('srt')
              setError('')
            }}
            className={`flex cursor-pointer items-center gap-1.5 border-b-2 py-3 text-[13px] font-medium transition-colors ${
              mode === 'srt'
                ? 'border-[#1E40AF] text-[#111827]'
                : 'border-transparent text-[#6B7280] hover:text-[#111827]'
            }`}
          >
            <FileText className="h-3.5 w-3.5" />
            本地字幕文件
          </button>
        </div>

        <div className="flex-1 overflow-y-auto px-6 py-5">
          {mode === 'url' ? (
            <div className="space-y-4">
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">B 站视频或合集链接</label>
                <input
                  type="text"
                  value={url}
                  onChange={(e) => setUrl(e.target.value)}
                  placeholder="https://www.bilibili.com/video/BV..."
                  className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] text-[#111827] focus:border-[#1E40AF] focus:outline-none"
                />
              </div>
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">课程名称</label>
                <input
                  type="text"
                  value={courseTitle}
                  onChange={(e) => setCourseTitle(e.target.value)}
                  className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] text-[#111827] focus:border-[#1E40AF] focus:outline-none"
                />
              </div>
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">多 P 拉取范围（已下载字幕自动断点续传跳过）</label>
                <select
                  value={maxParts}
                  onChange={(e) => setMaxParts(Number(e.target.value))}
                  className="w-full rounded-md border border-[#D1D5DB] bg-white px-3 py-2 text-[13px] text-[#111827] focus:border-[#1E40AF] focus:outline-none"
                >
                  <option value={1}>仅当前 / 第 1 集（最快）</option>
                  <option value={5}>批量拉取前 5 集</option>
                  <option value={15}>批量拉取前 15 集</option>
                  <option value={0}>拉取全部分 P（断点续传）</option>
                </select>
              </div>
              <p className="text-[12px] leading-relaxed text-[#6B7280]">
                后台通过本地 Python Worker 直连拉取元数据与 AI 字幕，自动执行术语纠偏并写入 SQLite 父子索引。
              </p>

              <button
                type="button"
                disabled={busy}
                onClick={handleSubmitUrl}
                className="flex w-full cursor-pointer items-center justify-center gap-2 rounded-md bg-[#1E40AF] px-4 py-2.5 text-[13px] font-medium text-white hover:bg-[#1E3A8A] disabled:cursor-wait disabled:opacity-60"
              >
                {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                {busy ? '正在摄取与建索引...' : '开始导入课程'}
              </button>

              {job && (
                <div className="mt-5 border-t border-[#E5E7EB] pt-4">
                  <div className="mb-3 grid grid-cols-4 gap-1.5">
                    {STEPS.map((st, idx) => {
                      const done = job.state === 'DONE' || (currentIdx >= 0 && idx < currentIdx)
                      const active = job.state === st.key && job.state !== 'DONE'
                      const failed = job.state === 'FAILED' && idx === 1
                      return (
                        <div
                          key={st.key}
                          className={`rounded py-1.5 text-center text-[11px] font-medium ${
                            failed
                              ? 'bg-[#FEE2E2] text-[#B91C1C]'
                              : done
                                ? 'bg-[#DCFCE7] text-[#15803D]'
                                : active
                                  ? 'bg-[#DBEAFE] text-[#1E40AF]'
                                  : 'bg-[#F3F4F6] text-[#9CA3AF]'
                          }`}
                        >
                          {st.label}
                        </div>
                      )
                    })}
                  </div>
                  <div className="flex items-start gap-2 text-[12.5px] text-[#374151]">
                    {job.state === 'DONE' ? (
                      <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-[#15803D]" />
                    ) : job.state === 'FAILED' ? (
                      <AlertCircle className="mt-0.5 h-4 w-4 shrink-0 text-[#B91C1C]" />
                    ) : (
                      <Loader2 className="mt-0.5 h-4 w-4 shrink-0 animate-spin text-[#1E40AF]" />
                    )}
                    <span className="break-all">{job.message}</span>
                  </div>
                </div>
              )}
            </div>
          ) : (
            <div className="space-y-4">
              <div className="grid grid-cols-3 gap-3">
                <div className="col-span-2">
                  <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">BV 号</label>
                  <input
                    type="text"
                    value={bvidInput}
                    onChange={(e) => setBvidInput(e.target.value)}
                    className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 font-mono text-[13px] focus:border-[#1E40AF] focus:outline-none"
                  />
                </div>
                <div>
                  <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">分 P</label>
                  <input
                    type="number"
                    min={1}
                    value={partIndex}
                    onChange={(e) => setPartIndex(Number(e.target.value) || 1)}
                    className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] focus:border-[#1E40AF] focus:outline-none"
                  />
                </div>
              </div>
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">课程名称</label>
                <input
                  type="text"
                  value={courseTitle}
                  onChange={(e) => setCourseTitle(e.target.value)}
                  className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] focus:border-[#1E40AF] focus:outline-none"
                />
              </div>
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">分 P 标题</label>
                <input
                  type="text"
                  value={videoTitle}
                  onChange={(e) => setVideoTitle(e.target.value)}
                  className="w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] focus:border-[#1E40AF] focus:outline-none"
                />
              </div>
              <div>
                <label className="mb-1.5 block text-[12px] font-medium text-[#374151]">选择 .srt 字幕文件</label>
                <input
                  type="file"
                  accept=".srt,.txt"
                  onChange={(e) => setSrtFile(e.target.files?.[0] ?? null)}
                  className="block w-full rounded-md border border-dashed border-[#D1D5DB] bg-[#F9FAFB] px-3 py-3 text-[12.5px] text-[#4B5563]"
                />
              </div>

              <button
                type="button"
                disabled={busy}
                onClick={handleUploadSrt}
                className="flex w-full cursor-pointer items-center justify-center gap-2 rounded-md bg-[#1E40AF] px-4 py-2.5 text-[13px] font-medium text-white hover:bg-[#1E3A8A] disabled:opacity-60"
              >
                {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                上传并建索引
              </button>

              {srtNotice && (
                <div className="flex items-start gap-2 rounded-md bg-[#F0FDF4] p-3 text-[12.5px] text-[#15803D]">
                  <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />
                  <span>{srtNotice}</span>
                </div>
              )}
            </div>
          )}

          {error && (
            <div className="mt-4 flex items-start gap-2 rounded-md bg-[#FEF2F2] p-3 text-[12.5px] text-[#B91C1C]">
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
              <span>{error}</span>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
