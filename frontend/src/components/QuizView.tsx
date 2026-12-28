import { useState, useEffect, useCallback } from 'react'
import { Play, Check, Loader2, RotateCcw } from 'lucide-react'
import { api, type GradeResult, type QuizQuestion, type WeaknessRecord } from '../api'
import { parseBilibiliJumpUrl, type VideoClip } from './VideoDockPlayer'

interface QuizViewProps {
  bvid: string
  onWeaknessCountChange: (count: number) => void
  onPlayClip: (clip: VideoClip) => void
}

export function QuizView({ bvid, onWeaknessCountChange, onPlayClip }: QuizViewProps) {
  const [topic, setTopic] = useState('Vibe Coding 与 SDD')
  const [questions, setQuestions] = useState<QuizQuestion[]>([])
  const [answers, setAnswers] = useState<Record<number, string>>({})
  const [grades, setGrades] = useState<Record<number, GradeResult>>({})
  const [genBusy, setGenBusy] = useState(false)
  const [gradingIdx, setGradingIdx] = useState<number | null>(null)
  const [quizNote, setQuizNote] = useState('')

  const [weakStatus, setWeakStatus] = useState<'active' | 'resolved'>('active')
  const [weaknesses, setWeaknesses] = useState<WeaknessRecord[]>([])

  const loadWeaknesses = useCallback(async () => {
    try {
      const [activeList, currentList] = await Promise.all([
        api.listWeaknesses(bvid, 'active'),
        weakStatus === 'active' ? Promise.resolve(null) : api.listWeaknesses(bvid, 'resolved'),
      ])
      onWeaknessCountChange(activeList.length)
      setWeaknesses(weakStatus === 'active' ? activeList : (currentList ?? []))
    } catch {
      // ignore initial empty load
    }
  }, [bvid, weakStatus, onWeaknessCountChange])

  useEffect(() => {
    loadWeaknesses()
  }, [loadWeaknesses])

  const handleGenerate = async () => {
    if (!topic.trim()) return
    setGenBusy(true)
    setQuizNote('')
    setGrades({})
    setAnswers({})
    try {
      const res = await api.generateQuiz(bvid, topic.trim(), 2)
      setQuestions(res.questions)
      if (res.questions.length === 0) {
        setQuizNote('未在当前课程中检索到该考点的片段，请换一个考点关键词。')
      }
    } catch (err) {
      setQuizNote(err instanceof Error ? err.message : '出题失败')
    } finally {
      setGenBusy(false)
    }
  }

  const handleGrade = async (idx: number) => {
    const q = questions[idx]
    if (!q) return
    setGradingIdx(idx)
    try {
      const res = await api.gradeQuiz({
        bvid,
        topic: q.topic,
        question: q.question,
        expectedPoints: q.expectedPoints,
        userAnswer: answers[idx] ?? '',
        evidenceChunkId: q.evidenceChunkId,
        jumpUrl: q.jumpUrl,
      })
      setGrades((prev) => ({ ...prev, [idx]: res }))
      await loadWeaknesses()
    } finally {
      setGradingIdx(null)
    }
  }

  const handleResolve = async (id: number) => {
    await api.resolveWeakness(id)
    await loadWeaknesses()
  }

  return (
    <div className="grid h-full grid-cols-1 divide-y divide-[#E5E7EB] lg:grid-cols-12 lg:divide-x lg:divide-y-0">
      {/* Left: Active Quiz Sheet */}
      <section className="overflow-y-auto px-8 py-6 lg:col-span-7">
        <h2 className="text-[15px] font-semibold text-[#111827]">考点自测</h2>
        <p className="mt-0.5 text-[12.5px] text-[#6B7280]">
          依据真实课程片段出题检验掌握度，未通过的题目自动写入右侧薄弱点记忆。
        </p>

        <div className="mt-4 flex gap-2">
          <input
            type="text"
            value={topic}
            onChange={(e) => setTopic(e.target.value)}
            placeholder="输入考点，如 Vibe Coding 与 SDD"
            className="flex-1 rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] focus:border-[#1E40AF] focus:outline-none"
          />
          <button
            type="button"
            disabled={genBusy}
            onClick={handleGenerate}
            className="inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-md bg-[#1E40AF] px-4 py-2 text-[13px] font-medium text-white hover:bg-[#1E3A8A] disabled:opacity-60"
          >
            {genBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            生成 2 道题
          </button>
        </div>

        {quizNote && <p className="mt-3 text-[13px] text-[#B45309]">{quizNote}</p>}

        <div className="mt-6 divide-y divide-[#E5E7EB]">
          {questions.map((q, idx) => {
            const g = grades[idx]
            return (
              <div key={idx} className="py-5 first:pt-0">
                <div className="flex items-start justify-between gap-3">
                  <div className="text-[14px] font-medium text-[#111827]">
                    <span className="tabular mr-2 font-mono text-[#6B7280]">{idx + 1}.</span>
                    {q.question}
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      const parsed = parseBilibiliJumpUrl(q.jumpUrl, bvid)
                      if (parsed) {
                        onPlayClip({
                          ...parsed,
                          title: q.topic,
                          subtitle: q.timeRange,
                          transcript: `题目：${q.question}\n参考要点：${q.expectedPoints}`,
                          jumpUrl: q.jumpUrl,
                        })
                      }
                    }}
                    className="tabular inline-flex shrink-0 cursor-pointer items-center gap-1 font-mono text-[12px] text-[#1E40AF] hover:underline"
                  >
                    <Play className="h-3 w-3 fill-current" />
                    {q.timeRange}
                  </button>
                </div>

                <textarea
                  rows={3}
                  value={answers[idx] ?? ''}
                  onChange={(e) => setAnswers((prev) => ({ ...prev, [idx]: e.target.value }))}
                  placeholder="用自己的话写出核心要点..."
                  className="mt-3 w-full rounded-md border border-[#D1D5DB] px-3 py-2 text-[13px] focus:border-[#1E40AF] focus:outline-none"
                />

                <div className="mt-2.5 flex items-center justify-between gap-3">
                  <button
                    type="button"
                    disabled={gradingIdx === idx}
                    onClick={() => handleGrade(idx)}
                    className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border border-[#111827] bg-[#111827] px-3.5 py-1.5 text-[12.5px] font-medium text-white hover:bg-[#374151] disabled:opacity-50"
                  >
                    {gradingIdx === idx && <Loader2 className="h-3 w-3 animate-spin" />}
                    提交批改
                  </button>

                  {g && (
                    <span
                      className={`tabular text-[13px] font-medium ${g.passed ? 'text-[#15803D]' : 'text-[#B91C1C]'}`}
                    >
                      {g.passed ? `通过 (${g.score}分)` : `未通过 (${g.score}分，已记入错题本)`}
                    </span>
                  )}
                </div>

                {g && (
                  <div className="mt-3 border-l-2 border-[#E5E7EB] pl-3 text-[13px] text-[#4B5563]">
                    <div>{g.feedback}</div>
                    <div className="mt-1 text-[12px] text-[#6B7280]">参考要点：{q.expectedPoints}</div>
                  </div>
                )}
              </div>
            )
          })}
        </div>
      </section>

      {/* Right: Weakness Memory Review Checklist */}
      <section className="overflow-y-auto bg-[#FAFAFB] px-7 py-6 lg:col-span-5">
        <div className="flex items-center justify-between">
          <h2 className="text-[15px] font-semibold text-[#111827]">薄弱点回跳清单</h2>
          <div className="flex items-center gap-3 text-[12.5px]">
            <button
              type="button"
              onClick={() => setWeakStatus('active')}
              className={`cursor-pointer font-medium ${weakStatus === 'active' ? 'text-[#111827] underline underline-offset-4' : 'text-[#6B7280]'}`}
            >
              待复习
            </button>
            <button
              type="button"
              onClick={() => setWeakStatus('resolved')}
              className={`cursor-pointer font-medium ${weakStatus === 'resolved' ? 'text-[#111827] underline underline-offset-4' : 'text-[#6B7280]'}`}
            >
              已掌握
            </button>
            <button
              type="button"
              onClick={loadWeaknesses}
              aria-label="刷新薄弱点清单"
              className="cursor-pointer text-[#6B7280] hover:text-[#111827]"
            >
              <RotateCcw className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>

        <div className="mt-4 divide-y divide-[#E5E7EB]">
          {weaknesses.length === 0 ? (
            <p className="py-10 text-[13px] text-[#6B7280]">
              {weakStatus === 'active' ? '当前没有待复习的薄弱点。' : '还没有标记为已掌握的记录。'}
            </p>
          ) : (
            weaknesses.map((w) => (
              <div key={w.id} className="py-4 first:pt-1">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-[13px] font-semibold text-[#111827]">{w.topic}</span>
                  <span className="tabular font-mono text-[11.5px] font-medium text-[#B91C1C]">
                    错 {w.wrongCount} 次
                  </span>
                </div>
                <p className="mt-1 text-[13px] text-[#374151]">{w.question}</p>
                <p className="mt-1 text-[12px] text-[#6B7280]">要点：{w.expectedPoints}</p>
                <div className="mt-2.5 flex items-center justify-between">
                  {w.jumpUrl ? (
                    <button
                      type="button"
                      onClick={() => {
                        const parsed = parseBilibiliJumpUrl(w.jumpUrl, bvid)
                        if (parsed) {
                          onPlayClip({
                            ...parsed,
                            title: `薄弱点：${w.topic}`,
                            subtitle: `历史错 ${w.wrongCount} 次`,
                            transcript: `自测题：${w.question}\n得分要点：${w.expectedPoints}`,
                            jumpUrl: w.jumpUrl,
                          })
                        }
                      }}
                      className="inline-flex cursor-pointer items-center gap-1 rounded bg-[#FEF08A]/70 px-2 py-0.5 text-[12px] font-medium text-[#111827] hover:bg-[#FEF08A]"
                    >
                      <Play className="h-3 w-3 fill-[#1E40AF] text-[#1E40AF]" />
                      回看漏听片段
                    </button>
                  ) : (
                    <span />
                  )}
                  {weakStatus === 'active' && (
                    <button
                      type="button"
                      onClick={() => handleResolve(w.id)}
                      className="inline-flex cursor-pointer items-center gap-1 text-[12px] font-medium text-[#4B5563] hover:text-[#15803D]"
                    >
                      <Check className="h-3.5 w-3.5" />
                      标记掌握
                    </button>
                  )}
                </div>
              </div>
            ))
          )}
        </div>
      </section>
    </div>
  )
}
