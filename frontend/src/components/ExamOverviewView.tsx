import { useEffect, useState, useCallback } from 'react'
import { Calendar, Play, Trash2, Check, ArrowRight, Plus, Loader2 } from 'lucide-react'
import { api, formatDuration, type ExamOverviewResponse } from '../api'
import { parseBilibiliJumpUrl, type VideoClip } from './VideoDockPlayer'

interface ExamOverviewViewProps {
  onSelectCourse: (bvid: string, title: string, nextMode: 'syllabus' | 'qa') => void
  onCoursesChanged: () => void
  onOpenImport: () => void
  onPlayClip: (clip: VideoClip) => void
}

function formatDaysLeft(daysLeft: number | null) {
  if (daysLeft === null) return { text: '未设日期', tone: 'text-[#9CA3AF]' }
  if (daysLeft < 0) return { text: `已过 ${Math.abs(daysLeft)} 天`, tone: 'text-[#6B7280]' }
  if (daysLeft === 0) return { text: '今天考试', tone: 'text-[#B91C1C] font-semibold' }
  if (daysLeft <= 7) return { text: `剩 ${daysLeft} 天`, tone: 'text-[#B91C1C] font-semibold' }
  if (daysLeft <= 21) return { text: `剩 ${daysLeft} 天`, tone: 'text-[#B45309] font-medium' }
  return { text: `剩 ${daysLeft} 天`, tone: 'text-[#374151]' }
}

export function ExamOverviewView({ onSelectCourse, onCoursesChanged, onOpenImport, onPlayClip }: ExamOverviewViewProps) {
  const [data, setData] = useState<ExamOverviewResponse | null>(null)
  const [loading, setLoading] = useState(true)
  const [confirmDelete, setConfirmDelete] = useState<string | null>(null)
  const [busyBvid, setBusyBvid] = useState<string | null>(null)

  const load = useCallback(async () => {
    setLoading(true)
    try {
      const res = await api.getExamOverview()
      setData(res)
    } catch {
      // ignore offline
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    load()
  }, [load])

  const handleDateChange = async (bvid: string, examDate: string) => {
    setBusyBvid(bvid)
    try {
      await api.updateExamDate(bvid, examDate)
      await load()
      onCoursesChanged()
    } finally {
      setBusyBvid(null)
    }
  }

  const handleDelete = async (bvid: string) => {
    setBusyBvid(bvid)
    try {
      await api.deleteCourse(bvid)
      setConfirmDelete(null)
      await load()
      onCoursesChanged()
    } finally {
      setBusyBvid(null)
    }
  }

  const handleResolveWeakness = async (id: number) => {
    await api.resolveWeakness(id)
    await load()
  }

  if (loading && !data) {
    return (
      <div className="flex h-full items-center justify-center gap-2 text-[13px] text-[#6B7280]">
        <Loader2 className="h-4 w-4 animate-spin text-[#1E40AF]" />
        正在汇总多门期末课程进度...
      </div>
    )
  }

  const overview = data ?? {
    totalCourses: 0,
    totalDurationSec: 0,
    totalMustWatchDurationSec: 0,
    overallSavedPercent: 0,
    totalActiveWeaknesses: 0,
    courses: [],
    topWeaknesses: [],
  }

  return (
    <div className="flex h-full flex-col overflow-hidden">
      {/* Top Quiet Summary Bar */}
      <div className="grid shrink-0 grid-cols-2 border-b border-[#E5E7EB] bg-[#F7F8FA] sm:grid-cols-4">
        <div className="border-r border-[#E5E7EB] px-7 py-4">
          <div className="text-[12px] text-[#6B7280]">期末备考科目</div>
          <div className="tabular mt-1 font-mono text-[20px] font-semibold text-[#111827]">
            {overview.totalCourses}
            <span className="ml-1 text-[12px] font-normal text-[#6B7280]">门</span>
          </div>
        </div>
        <div className="border-r border-[#E5E7EB] px-7 py-4">
          <div className="text-[12px] text-[#6B7280]">原始总时长</div>
          <div className="tabular mt-1 font-mono text-[20px] font-semibold text-[#111827]">
            {formatDuration(overview.totalDurationSec)}
          </div>
        </div>
        <div className="border-r border-[#E5E7EB] px-7 py-4">
          <div className="text-[12px] text-[#6B7280]">考纲压缩必看</div>
          <div className="tabular mt-1 flex items-baseline gap-2 font-mono text-[20px] font-semibold text-[#1E40AF]">
            <span>{formatDuration(overview.totalMustWatchDurationSec)}</span>
            {overview.overallSavedPercent > 0 && (
              <span className="rounded bg-[#FEF08A] px-1.5 py-0.5 text-[11px] font-medium text-[#111827]">
                省 {overview.overallSavedPercent}%
              </span>
            )}
          </div>
        </div>
        <div className="px-7 py-4">
          <div className="text-[12px] text-[#6B7280]">全科待巩固错题</div>
          <div className="tabular mt-1 font-mono text-[20px] font-semibold text-[#B91C1C]">
            {overview.totalActiveWeaknesses}
            <span className="ml-1 text-[12px] font-normal text-[#6B7280]">道</span>
          </div>
        </div>
      </div>

      {/* Two-column Split: Left Courses & Countdown, Right Cross-course Weaknesses */}
      <div className="grid min-h-0 flex-1 grid-cols-1 divide-y divide-[#E5E7EB] lg:grid-cols-12 lg:divide-x lg:divide-y-0">
        {/* Left: Multi-course Exam Schedule */}
        <section className="flex min-h-0 flex-col lg:col-span-7">
          <div className="flex shrink-0 items-center justify-between border-b border-[#E5E7EB] px-7 py-3.5">
            <div>
              <h2 className="text-[14px] font-semibold text-[#111827]">多科考试倒计时与时长压缩</h2>
              <p className="text-[12px] text-[#6B7280]">为每门课设置考试日期，自动按紧急度排序；支持安全级联删除误导课程</p>
            </div>
            <button
              type="button"
              onClick={onOpenImport}
              className="inline-flex cursor-pointer items-center gap-1 rounded-md bg-[#1E40AF] px-3 py-1.5 text-[12.5px] font-medium text-white hover:bg-[#1E3A8A]"
            >
              <Plus className="h-3.5 w-3.5" />
              添加科目
            </button>
          </div>

          <div className="flex-1 overflow-y-auto divide-y divide-[#E5E7EB]">
            {overview.courses.length === 0 ? (
              <div className="px-7 py-12 text-center text-[13px] text-[#6B7280]">
                尚未导入任何课程。点击右上角「添加科目」导入你的第一门期末课。
              </div>
            ) : (
              overview.courses.map((course) => {
                const badge = formatDaysLeft(course.daysLeft)
                const isConfirming = confirmDelete === course.bvid
                return (
                  <div key={course.id} className="px-7 py-4 hover:bg-[#FAFAFB]">
                    <div className="flex flex-wrap items-start justify-between gap-3">
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2.5">
                          <h3 className="truncate text-[14.5px] font-semibold text-[#111827]">{course.title}</h3>
                          <span className="rounded bg-[#F3F4F6] px-1.5 py-0.5 font-mono text-[11px] text-[#4B5563]">
                            {course.bvid}
                          </span>
                          <span className={`tabular text-[12px] ${badge.tone}`}>{badge.text}</span>
                        </div>
                        <div className="tabular mt-1.5 flex flex-wrap items-center gap-4 text-[12px] text-[#6B7280]">
                          <span>
                            {course.videoCount} 集 · {course.chunkCount} 检索片
                          </span>
                          <span>
                            总长 {formatDuration(course.totalDurationSec)} → 必看{' '}
                            <strong className="font-medium text-[#111827]">
                              {formatDuration(course.mustWatchDurationSec)}
                            </strong>
                            {course.savedPercent > 0 && `（省 ${course.savedPercent}%）`}
                          </span>
                          <span>考纲 {course.syllabusTopicCount} 条</span>
                          {course.activeWeaknessCount > 0 && (
                            <span className="text-[#B91C1C]">错题 {course.activeWeaknessCount}</span>
                          )}
                        </div>
                      </div>

                      {/* Inline Exam Date Picker */}
                      <div className="flex items-center gap-2">
                        <label className="inline-flex items-center gap-1.5 rounded border border-[#D1D5DB] bg-white px-2 py-1 text-[12px] text-[#4B5563]">
                          <Calendar className="h-3.5 w-3.5 text-[#6B7280]" />
                          <input
                            type="date"
                            value={course.examDate || ''}
                            disabled={busyBvid === course.bvid}
                            onChange={(e) => handleDateChange(course.bvid, e.target.value)}
                            aria-label={`${course.title} 考试日期`}
                            className="bg-transparent font-mono text-[12px] text-[#111827] focus:outline-none"
                          />
                        </label>
                      </div>
                    </div>

                    <div className="mt-3 flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() => onSelectCourse(course.bvid, course.title, 'syllabus')}
                          className="inline-flex cursor-pointer items-center gap-1 rounded border border-[#D1D5DB] bg-white px-2.5 py-1 text-[12px] font-medium text-[#111827] hover:border-[#1E40AF] hover:text-[#1E40AF]"
                        >
                          考纲路径
                          <ArrowRight className="h-3 w-3" />
                        </button>
                        <button
                          type="button"
                          onClick={() => onSelectCourse(course.bvid, course.title, 'qa')}
                          className="inline-flex cursor-pointer items-center gap-1 rounded border border-[#E5E7EB] bg-white px-2.5 py-1 text-[12px] text-[#4B5563] hover:border-[#1E40AF] hover:text-[#1E40AF]"
                        >
                          单科提问
                        </button>
                      </div>

                      {isConfirming ? (
                        <div className="flex items-center gap-2 text-[12px]">
                          <span className="text-[#B91C1C]">将级联清除索引/考纲/错题，确认？</span>
                          <button
                            type="button"
                            disabled={busyBvid === course.bvid}
                            onClick={() => handleDelete(course.bvid)}
                            className="cursor-pointer rounded bg-[#B91C1C] px-2.5 py-1 font-medium text-white hover:bg-[#991B1B]"
                          >
                            确认删除
                          </button>
                          <button
                            type="button"
                            onClick={() => setConfirmDelete(null)}
                            className="cursor-pointer rounded border border-[#D1D5DB] px-2 py-1 text-[#4B5563] hover:bg-[#F3F4F6]"
                          >
                            取消
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => setConfirmDelete(course.bvid)}
                          className="inline-flex cursor-pointer items-center gap-1 rounded px-2 py-1 text-[12px] text-[#9CA3AF] hover:bg-[#FEF2F2] hover:text-[#B91C1C]"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                          删除
                        </button>
                      )}
                    </div>
                  </div>
                )
              })
            )}
          </div>
        </section>

        {/* Right: Cross-course Prioritized Weaknesses */}
        <section className="flex min-h-0 flex-col bg-[#FAFAFB] lg:col-span-5">
          <div className="shrink-0 border-b border-[#E5E7EB] bg-white px-6 py-3.5">
            <h2 className="text-[14px] font-semibold text-[#111827]">全科考前必刷薄弱点</h2>
            <p className="text-[12px] text-[#6B7280]">按最近考试科目与历史错误次数自动置顶，一键回跳原讲解秒数</p>
          </div>

          <div className="flex-1 overflow-y-auto divide-y divide-[#E5E7EB]">
            {overview.topWeaknesses.length === 0 ? (
              <div className="px-6 py-12 text-center text-[13px] text-[#6B7280]">
                当前没有未掌握的跨科薄弱点。去「自测错题」做几道自测题吧。
              </div>
            ) : (
              overview.topWeaknesses.map((w) => (
                <div key={w.id} className="bg-white px-6 py-4">
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex min-w-0 items-center gap-2">
                      <span className="truncate rounded bg-[#F3F4F6] px-1.5 py-0.5 text-[11px] font-medium text-[#374151]">
                        {w.courseTitle}
                      </span>
                      <span className="truncate text-[13px] font-semibold text-[#111827]">{w.topic}</span>
                    </div>
                    <span className="tabular shrink-0 font-mono text-[11.5px] font-semibold text-[#B91C1C]">
                      错 {w.wrongCount} 次
                    </span>
                  </div>
                  <p className="mt-1.5 text-[12.5px] leading-relaxed text-[#374151]">{w.question}</p>
                  <p className="mt-1 text-[12px] text-[#6B7280]">要点：{w.expectedPoints}</p>
                  <div className="mt-2.5 flex items-center justify-between">
                    {w.jumpUrl ? (
                      <button
                        type="button"
                        onClick={() => {
                          const parsed = parseBilibiliJumpUrl(w.jumpUrl, w.bvid)
                          if (parsed) {
                            onPlayClip({
                              ...parsed,
                              title: `${w.courseTitle} · ${w.topic}`,
                              subtitle: `历史错 ${w.wrongCount} 次`,
                              transcript: `自测题：${w.question}\n得分要点：${w.expectedPoints}`,
                              jumpUrl: w.jumpUrl,
                            })
                          }
                        }}
                        className="inline-flex cursor-pointer items-center gap-1 rounded bg-[#FEF08A]/70 px-2 py-0.5 font-mono text-[11.5px] font-medium text-[#111827] hover:bg-[#FEF08A]"
                      >
                        <Play className="h-3 w-3 fill-[#1E40AF] text-[#1E40AF]" />
                        回看讲解
                      </button>
                    ) : (
                      <span />
                    )}
                    <button
                      type="button"
                      onClick={() => handleResolveWeakness(w.id)}
                      className="inline-flex cursor-pointer items-center gap-1 rounded border border-[#E5E7EB] px-2 py-0.5 text-[11.5px] text-[#4B5563] hover:border-[#15803D] hover:text-[#15803D]"
                    >
                      <Check className="h-3 w-3" />
                      标记已掌握
                    </button>
                  </div>
                </div>
              ))
            )}
          </div>
        </section>
      </div>
    </div>
  )
}
