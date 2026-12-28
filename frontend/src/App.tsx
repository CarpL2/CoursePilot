import { useState, useEffect, useCallback } from 'react'
import { CalendarClock, ListChecks, Search, ClipboardCheck, Plus, RefreshCw, Trash2 } from 'lucide-react'
import { api, formatDuration, type CourseSummary } from './api'
import { ImportDrawer } from './components/ImportDrawer'
import { ExamOverviewView } from './components/ExamOverviewView'
import { SyllabusView } from './components/SyllabusView'
import { QaView } from './components/QaView'
import { QuizView } from './components/QuizView'
import { VideoDockPlayer, type VideoClip } from './components/VideoDockPlayer'

type Mode = 'overview' | 'syllabus' | 'qa' | 'quiz'

export default function App() {
  const [mode, setMode] = useState<Mode>('overview')
  const [online, setOnline] = useState(false)
  const [courses, setCourses] = useState<CourseSummary[]>([])
  const [activeBvid, setActiveBvid] = useState('BV1vcSczNEGb')
  const [activeTitle, setActiveTitle] = useState('从 Vibe Coding 到 SDD')
  const [weakCount, setWeakCount] = useState(0)
  const [drawerOpen, setDrawerOpen] = useState(false)
  const [activeClip, setActiveClip] = useState<VideoClip | null>(null)

  const handlePlayClip = useCallback((clip: VideoClip) => {
    setActiveClip({ ...clip, nonce: Date.now() })
  }, [])

  const refreshCourses = useCallback(async () => {
    try {
      const list = await api.listCourses()
      setCourses(list)
      if (list.length > 0 && !list.some((c) => c.bvid === activeBvid)) {
        setActiveBvid(list[0].bvid)
        setActiveTitle(list[0].title)
      }
    } catch {
      // ignore if backend offline
    }
  }, [activeBvid])

  useEffect(() => {
    api
      .health()
      .then(() => setOnline(true))
      .catch(() => setOnline(false))
    refreshCourses()
  }, [refreshCourses])

  useEffect(() => {
    if (!activeBvid) {
      setWeakCount(0)
      return
    }
    api
      .listWeaknesses(activeBvid, 'active')
      .then((list) => setWeakCount(list.length))
      .catch(() => setWeakCount(0))
  }, [activeBvid])

  const handleQuickDelete = async (e: React.MouseEvent, course: CourseSummary) => {
    e.stopPropagation()
    if (!window.confirm(`确认删除课程「${course.title}」（${course.bvid}）？将级联清空其字幕索引、考纲与错题记录。`)) {
      return
    }
    await api.deleteCourse(course.bvid)
    refreshCourses()
  }

  const activeCourse = courses.find((c) => c.bvid === activeBvid)

  return (
    <div className="flex h-screen overflow-hidden bg-white text-[#111827]">
      {/* Left Navigation Rail */}
      <aside className="flex w-60 shrink-0 flex-col border-r border-[#E5E7EB] bg-[#F7F8FA]">
        <div className="flex h-14 items-center justify-between border-b border-[#E5E7EB] px-4">
          <div className="flex items-center gap-2">
            <span className="flex h-6 w-6 items-center justify-center rounded bg-[#111827] text-[12px] font-bold text-white">
              航
            </span>
            <span className="text-[14.5px] font-semibold tracking-tight text-[#111827]">CoursePilot</span>
          </div>
          <span
            title={online ? '后端服务在线' : '后端服务未连接'}
            className={`h-2 w-2 rounded-full ${online ? 'bg-[#15803D]' : 'bg-[#D1D5DB]'}`}
          />
        </div>

        {/* Workspace Modes */}
        <nav className="space-y-0.5 px-2.5 py-3">
          {(
            [
              ['overview', '期末总览', CalendarClock],
              ['syllabus', '考纲路径', ListChecks],
              ['qa', '以题定位', Search],
              ['quiz', '自测错题', ClipboardCheck],
            ] as const
          ).map(([id, label, Icon]) => {
            const selected = mode === id
            return (
              <button
                key={id}
                type="button"
                onClick={() => setMode(id)}
                className={`flex w-full cursor-pointer items-center justify-between rounded-md px-2.5 py-2 text-[13.5px] font-medium transition-colors ${
                  selected ? 'bg-white text-[#111827] ring-1 ring-[#E5E7EB]' : 'text-[#4B5563] hover:bg-[#ECEEF2] hover:text-[#111827]'
                }`}
              >
                <span className="flex items-center gap-2.5">
                  <Icon className={`h-4 w-4 ${selected ? 'text-[#1E40AF]' : 'text-[#6B7280]'}`} />
                  {label}
                </span>
                {id === 'quiz' && weakCount > 0 && (
                  <span className="tabular font-mono text-[11.5px] font-semibold text-[#B91C1C]">{weakCount}</span>
                )}
              </button>
            )
          })}
        </nav>

        {/* Indexed Courses List */}
        <div className="mt-2 flex min-h-0 flex-1 flex-col border-t border-[#E5E7EB] px-2.5 pt-3">
          <div className="mb-2 flex items-center justify-between px-2">
            <span className="text-[12px] font-medium text-[#6B7280]">期末课程 ({courses.length})</span>
            <button
              type="button"
              onClick={refreshCourses}
              aria-label="刷新课程列表"
              className="cursor-pointer rounded p-1 text-[#6B7280] hover:bg-[#ECEEF2] hover:text-[#111827]"
            >
              <RefreshCw className="h-3 w-3" />
            </button>
          </div>

          <div className="flex-1 space-y-1 overflow-y-auto pb-3">
            {courses.length === 0 ? (
              <p className="px-2 py-2 text-[12px] text-[#9CA3AF]">暂无已索引课程</p>
            ) : (
              courses.map((c) => {
                const isCur = c.bvid === activeBvid
                return (
                  <div
                    key={c.id}
                    onClick={() => {
                      setActiveBvid(c.bvid)
                      setActiveTitle(c.title)
                      if (mode === 'overview') {
                        setMode('syllabus')
                      }
                    }}
                    role="button"
                    tabIndex={0}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') {
                        setActiveBvid(c.bvid)
                        setActiveTitle(c.title)
                      }
                    }}
                    className={`group relative w-full cursor-pointer rounded-md border-l-2 px-2.5 py-2 text-left transition-colors ${
                      isCur
                        ? 'border-[#1E40AF] bg-white text-[#111827]'
                        : 'border-transparent text-[#4B5563] hover:bg-[#ECEEF2]'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-1">
                      <span className="truncate text-[13px] font-medium">{c.title}</span>
                      <button
                        type="button"
                        onClick={(e) => handleQuickDelete(e, c)}
                        title="删除课程"
                        aria-label={`删除课程 ${c.title}`}
                        className="hidden shrink-0 cursor-pointer rounded p-0.5 text-[#9CA3AF] hover:bg-[#FEF2F2] hover:text-[#B91C1C] group-hover:inline-flex"
                      >
                        <Trash2 className="h-3 w-3" />
                      </button>
                    </div>
                    <div className="tabular mt-0.5 flex items-center justify-between font-mono text-[11px] text-[#9CA3AF]">
                      <span>{c.examDate ? c.examDate.slice(5) : c.bvid}</span>
                      <span>{c.videoCount}P</span>
                    </div>
                  </div>
                )
              })
            )}
          </div>

          <div className="border-t border-[#E5E7EB] py-3">
            <button
              type="button"
              onClick={() => setDrawerOpen(true)}
              className="flex w-full cursor-pointer items-center justify-center gap-1.5 rounded-md border border-[#D1D5DB] bg-white px-3 py-2 text-[13px] font-medium text-[#111827] hover:bg-[#F9FAFB]"
            >
              <Plus className="h-3.5 w-3.5" />
              导入课程
            </button>
          </div>
        </div>
      </aside>

      {/* Main Content Area */}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex h-14 shrink-0 items-center justify-between border-b border-[#E5E7EB] bg-white px-8">
          {mode === 'overview' ? (
            <div className="flex items-center gap-3">
              <h1 className="text-[15px] font-semibold text-[#111827]">期末备考总览</h1>
              <span className="text-[12.5px] text-[#6B7280]">统一管理多门考试课程、压缩必看时长与跨科薄弱点</span>
            </div>
          ) : (
            <div className="flex min-w-0 items-center gap-3">
              <h1 className="truncate text-[15px] font-semibold text-[#111827]">{activeTitle}</h1>
              <input
                type="text"
                value={activeBvid}
                onChange={(e) => setActiveBvid(e.target.value)}
                aria-label="当前课程 BV 号"
                className="w-32 rounded border border-transparent bg-[#F3F4F6] px-2 py-0.5 font-mono text-[12px] text-[#4B5563] focus:border-[#1E40AF] focus:bg-white focus:outline-none"
              />
              {activeCourse && (
                <span className="tabular hidden text-[12px] text-[#6B7280] sm:inline">
                  {activeCourse.videoCount} 集，共 {formatDuration(activeCourse.totalDuration)}
                  {activeCourse.examDate && ` · 考试日 ${activeCourse.examDate}`}
                </span>
              )}
            </div>
          )}
        </header>

        <div className="flex min-h-0 flex-1 flex-col overflow-hidden lg:flex-row">
          <main className="min-h-0 min-w-0 flex-1 overflow-hidden">
            {mode === 'overview' && (
              <ExamOverviewView
                onSelectCourse={(bv, title, nextMode) => {
                  setActiveBvid(bv)
                  setActiveTitle(title)
                  setMode(nextMode)
                }}
                onCoursesChanged={refreshCourses}
                onOpenImport={() => setDrawerOpen(true)}
                onPlayClip={handlePlayClip}
              />
            )}
            {mode === 'syllabus' && (
              <SyllabusView bvid={activeBvid} courseTitle={activeTitle} onPlayClip={handlePlayClip} />
            )}
            {mode === 'qa' && <QaView bvid={activeBvid} courseTitle={activeTitle} onPlayClip={handlePlayClip} />}
            {mode === 'quiz' && (
              <QuizView bvid={activeBvid} onWeaknessCountChange={setWeakCount} onPlayClip={handlePlayClip} />
            )}
          </main>

          <VideoDockPlayer
            clip={activeClip}
            onClose={() => setActiveClip(null)}
            onReplay={() => setActiveClip((prev) => (prev ? { ...prev, nonce: Date.now() } : null))}
          />
        </div>
      </div>

      <ImportDrawer
        open={drawerOpen}
        defaultBvid={activeBvid}
        defaultTitle={activeTitle}
        onClose={() => setDrawerOpen(false)}
        onImported={(bv, title) => {
          setActiveBvid(bv)
          setActiveTitle(title)
          refreshCourses()
        }}
      />
    </div>
  )
}
