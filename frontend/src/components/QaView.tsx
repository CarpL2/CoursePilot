import { useState, useRef, useEffect } from 'react'
import { Send, Play, ShieldCheck, ShieldAlert, Loader2, Layers, BookOpen } from 'lucide-react'
import { api, formatClock, type QaResponse } from '../api'
import type { VideoClip } from './VideoDockPlayer'

interface QaViewProps {
  bvid: string
  courseTitle: string
  onPlayClip: (clip: VideoClip) => void
}

interface Turn {
  id: number
  query: string
  response?: QaResponse
  error?: string
  loading?: boolean
}

const SAMPLE_PROMPTS = [
  'Vibe Coding 和 SDD 的核心区别是什么？',
  '课程里提到了哪些 AI 编程工具？',
  '量子纠缠的贝尔不等式如何推导？',
]

const INTENT_LABELS: Record<string, string> = {
  CONCEPT_LOCATE: '概念定位',
  CROSS_PART_COMPARE: '跨分P对比',
  SYLLABUS_CHECK: '考纲核查',
  WEAKNESS_REVIEW: '薄弱点复习',
}

function renderFormattedText(text: string) {
  const lines = text.split('\n')
  return lines.map((line, i) => {
    const parts = line.split(/(\*\*[^*]+\*\*|`[^`]+`)/g)
    return (
      <p key={i} className={i > 0 ? 'mt-2' : ''}>
        {parts.map((part, idx) => {
          if (part.startsWith('**') && part.endsWith('**')) {
            return (
              <strong key={idx} className="font-semibold text-[#111827]">
                {part.slice(2, -2)}
              </strong>
            )
          }
          if (part.startsWith('`') && part.endsWith('`')) {
            return (
              <code key={idx} className="rounded bg-[#F3F4F6] px-1.5 py-0.5 font-mono text-[12.5px] text-[#111827]">
                {part.slice(1, -1)}
              </code>
            )
          }
          return <span key={idx}>{part}</span>
        })}
      </p>
    )
  })
}

export function QaView({ bvid, courseTitle, onPlayClip }: QaViewProps) {
  const [scope, setScope] = useState<'current' | 'all'>('current')
  const [query, setQuery] = useState('')
  const [turns, setTurns] = useState<Turn[]>([])
  const [busy, setBusy] = useState(false)
  const bottomRef = useRef<HTMLDivElement | null>(null)

  const targetBvid = scope === 'all' ? 'ALL' : bvid

  useEffect(() => {
    let active = true
    api
      .getQaHistory(targetBvid, 20)
      .then((history) => {
        if (!active) return
        setTurns(
          history.map((h) => ({
            id: h.id,
            query: h.query,
            response: {
              query: h.query,
              answer: h.answer,
              refused: h.refused,
              degraded: h.degraded,
              citationValid: h.citationValid,
              citations: h.citations,
              invalidCitations: [],
              tokensIn: h.tokensIn,
              tokensOut: h.tokensOut,
              latencyMs: h.latencyMs,
              pipeline: h.intent
                ? {
                    intent: h.intent,
                    planFallback: false,
                    planCorrections: [],
                    retrievedCandidates: h.citations.length,
                    assembledEvidences: h.citations.length,
                    budgetTruncated: false,
                    syllabusInjected: 0,
                    weaknessesInjected: 0,
                  }
                : undefined,
            },
          })),
        )
      })
      .catch(() => {
        if (active) setTurns([])
      })
    return () => {
      active = false
    }
  }, [targetBvid])

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth' })
  }, [turns])

  const submitQuery = async (text: string) => {
    const trimmed = text.trim()
    if (!trimmed || busy) return
    const turnId = Date.now()
    setTurns((prev) => [...prev, { id: turnId, query: trimmed, loading: true }])
    setQuery('')
    setBusy(true)
    try {
      const res = await api.askQuestion(trimmed, targetBvid, 3)
      setTurns((prev) => prev.map((t) => (t.id === turnId ? { ...t, loading: false, response: res } : t)))
    } catch (err) {
      setTurns((prev) =>
        prev.map((t) =>
          t.id === turnId ? { ...t, loading: false, error: err instanceof Error ? err.message : '请求失败' } : t,
        ),
      )
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="flex h-full flex-col">
      {/* Scope Switch Bar */}
      <div className="flex shrink-0 items-center justify-between border-b border-[#E5E7EB] bg-[#F7F8FA] px-8 py-2.5">
        <div className="inline-flex rounded-md border border-[#E5E7EB] bg-white p-0.5 text-[12px]">
          <button
            type="button"
            onClick={() => setScope('current')}
            className={`inline-flex cursor-pointer items-center gap-1.5 rounded px-2.5 py-1 font-medium transition-colors ${
              scope === 'current' ? 'bg-[#111827] text-white' : 'text-[#4B5563] hover:text-[#111827]'
            }`}
          >
            <BookOpen className="h-3.5 w-3.5" />
            当前课程（{courseTitle}）
          </button>
          <button
            type="button"
            onClick={() => setScope('all')}
            className={`inline-flex cursor-pointer items-center gap-1.5 rounded px-2.5 py-1 font-medium transition-colors ${
              scope === 'all' ? 'bg-[#1E40AF] text-white' : 'text-[#4B5563] hover:text-[#111827]'
            }`}
          >
            <Layers className="h-3.5 w-3.5" />
            全部期末课程（跨科检索）
          </button>
        </div>
        <span className="text-[12px] text-[#6B7280]">问答记录已自动持久化至本地 SQLite</span>
      </div>

      <div className="flex-1 overflow-y-auto px-8 py-7">
        <div className="max-w-[74ch]">
          {turns.length === 0 ? (
            <div className="pt-8">
              <h2 className="text-[18px] font-semibold tracking-tight text-[#111827]">输入真题或疑问，定位到讲清那一秒</h2>
              <p className="mt-1.5 text-[13.5px] text-[#6B7280]">
                {scope === 'all'
                  ? '当前处于跨科检索模式：将同时检索你所有期末课程的父子时间片，并经确定性校验器核对时间戳。'
                  : '所有回答仅依据当前课程的父子时间片证据，并自动按意图注入考纲重点或错题提醒；课程未讲到的内容会直接拒答。'}
              </p>
              <div className="mt-6 space-y-2 border-t border-[#E5E7EB] pt-5">
                <div className="text-[12px] font-medium text-[#6B7280]">试试这些问题</div>
                {SAMPLE_PROMPTS.map((p) => (
                  <button
                    key={p}
                    type="button"
                    onClick={() => submitQuery(p)}
                    className="block w-full cursor-pointer rounded-md border border-[#E5E7EB] px-3.5 py-2.5 text-left text-[13.5px] text-[#111827] hover:border-[#1E40AF] hover:bg-[#F9FAFB]"
                  >
                    {p}
                  </button>
                ))}
              </div>
            </div>
          ) : (
            <div className="divide-y divide-[#E5E7EB]">
              {turns.map((turn) => (
                <article key={turn.id} className="py-6 first:pt-0">
                  <h3 className="text-[15.5px] font-semibold text-[#111827]">{turn.query}</h3>

                  {turn.loading && (
                    <div className="mt-3 flex items-center gap-2 text-[13px] text-[#6B7280]">
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-[#1E40AF]" />
                      正在执行意图规划、检索父子时间片并校验引用...
                    </div>
                  )}

                  {turn.error && <p className="mt-3 text-[13px] text-[#B91C1C]">{turn.error}</p>}

                  {turn.response && (
                    <div className="mt-3">
                      <div className="text-[14px] leading-[1.75] text-[#1F2937]">
                        {renderFormattedText(turn.response.answer)}
                      </div>

                      {turn.response.citations.length > 0 && (
                        <div className="mt-4 flex flex-wrap items-center gap-2">
                          {turn.response.citations.map((c) => (
                            <button
                              key={`${c.id}-${c.chunkId}`}
                              type="button"
                              onClick={() =>
                                onPlayClip({
                                  bvid: c.bvid || bvid,
                                  partIndex: c.partIndex,
                                  startSec: c.startSec,
                                  endSec: c.endSec,
                                  title: `[${c.id}] ${turn.query}`,
                                  subtitle: c.videoTitle,
                                  transcript: c.childText,
                                  jumpUrl: c.jumpUrl,
                                })
                              }
                              title={c.childText}
                              className="tabular inline-flex cursor-pointer items-center gap-1.5 rounded border border-[#E5E7EB] bg-[#FEF08A]/55 px-2.5 py-1 font-mono text-[12px] font-medium text-[#111827] hover:border-[#1E40AF] hover:bg-[#FEF08A]"
                            >
                              <Play className="h-3 w-3 fill-[#1E40AF] text-[#1E40AF]" />
                              <span>[{c.id}]</span>
                              {scope === 'all' && <span className="text-[#4B5563]">{c.bvid}</span>}
                              <span>
                                P{c.partIndex} {formatClock(c.startSec)}
                              </span>
                            </button>
                          ))}
                        </div>
                      )}

                      <div className="tabular mt-3 flex flex-wrap items-center gap-4 text-[12px] text-[#6B7280]">
                        {turn.response.citationValid ? (
                          <span className="inline-flex items-center gap-1 text-[#15803D]">
                            <ShieldCheck className="h-3.5 w-3.5" />
                            引用校验通过
                          </span>
                        ) : (
                          <span className="inline-flex items-center gap-1 text-[#B91C1C]">
                            <ShieldAlert className="h-3.5 w-3.5" />
                            已拦截未验证引用
                          </span>
                        )}
                        {turn.response.pipeline?.intent && (
                          <span className="rounded bg-[#F3F4F6] px-1.5 py-0.5 text-[11px] text-[#374151]">
                            {INTENT_LABELS[turn.response.pipeline.intent] ?? turn.response.pipeline.intent}
                          </span>
                        )}
                        {turn.response.refused && <span className="text-[#B45309]">证据不足，已确定性拒答</span>}
                        {turn.response.degraded && <span className="text-[#B45309]">模型不可用，已降级为词法定位</span>}
                        <span>{turn.response.latencyMs} ms</span>
                        <span>
                          Tokens {turn.response.tokensIn} / {turn.response.tokensOut}
                        </span>
                      </div>
                    </div>
                  )}
                </article>
              ))}
              <div ref={bottomRef} />
            </div>
          )}
        </div>
      </div>

      {/* Sticky Bottom Composer */}
      <div className="border-t border-[#E5E7EB] bg-white px-8 py-4">
        <div className="flex max-w-[74ch] items-end gap-3">
          <textarea
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
                e.preventDefault()
                submitQuery(query)
              }
            }}
            rows={2}
            placeholder={
              scope === 'all'
                ? '跨全部已索引期末课程提问（Ctrl + Enter 发送）'
                : '输入真题或知识点疑问（Ctrl + Enter 发送）'
            }
            className="flex-1 resize-none rounded-md border border-[#D1D5DB] px-3.5 py-2.5 text-[13.5px] text-[#111827] focus:border-[#1E40AF] focus:outline-none"
          />
          <button
            type="button"
            disabled={busy || !query.trim()}
            onClick={() => submitQuery(query)}
            className="inline-flex h-[42px] cursor-pointer items-center gap-1.5 rounded-md bg-[#1E40AF] px-4 text-[13px] font-medium text-white hover:bg-[#1E3A8A] disabled:opacity-40"
          >
            <Send className="h-3.5 w-3.5" />
            定位
          </button>
        </div>
      </div>
    </div>
  )
}
