export interface CourseSummary {
  id: number
  bvid: string
  title: string
  totalDuration: number
  videoCount: number
  chunkCount: number
  examDate: string
}

export interface ContextPipelineMetrics {
  intent: string
  planFallback: boolean
  planCorrections: string[]
  retrievedCandidates: number
  assembledEvidences: number
  budgetTruncated: boolean
  syllabusInjected: number
  weaknessesInjected: number
}

export interface QaHistoryItem {
  id: number
  bvid: string
  query: string
  answer: string
  refused: boolean
  degraded: boolean
  citationValid: boolean
  citations: EvidenceItem[]
  intent: string
  latencyMs: number
  tokensIn: number
  tokensOut: number
  createdAt: string
}

export interface ExamCourseCard {
  id: number
  bvid: string
  title: string
  examDate: string
  daysLeft: number | null
  videoCount: number
  chunkCount: number
  totalDurationSec: number
  mustWatchDurationSec: number
  savedPercent: number
  syllabusTopicCount: number
  activeWeaknessCount: number
}

export interface CrossCourseWeakness {
  id: number
  courseId: number
  bvid: string
  courseTitle: string
  examDate: string
  topic: string
  question: string
  expectedPoints: string
  wrongCount: number
  jumpUrl: string
  updatedAt: string
}

export interface ExamOverviewResponse {
  totalCourses: number
  totalDurationSec: number
  totalMustWatchDurationSec: number
  overallSavedPercent: number
  totalActiveWeaknesses: number
  courses: ExamCourseCard[]
  topWeaknesses: CrossCourseWeakness[]
}

export interface IngestJob {
  jobId: string
  bvid: string
  url: string
  state: 'PENDING' | 'FETCHING' | 'INDEXING' | 'DONE' | 'FAILED'
  message: string
  indexedParts: number
}

export interface IngestResult {
  courseId: number
  videoId: number
  bvid: string
  partIndex: number
  rawSegmentCount: number
  parentCount: number
  childCount: number
  polishReplacements: Record<string, number>
}

export interface EvidenceItem {
  id: string
  chunkId: number
  bvid: string
  partIndex: number
  videoTitle: string
  startSec: number
  endSec: number
  childText: string
  parentContext: string
  jumpUrl: string
}

export interface SyllabusItem {
  id: number
  courseId: number
  sourceFile: string
  pageRef: string
  topic: string
  detail: string
}

export interface SyllabusState {
  bvid: string
  items: SyllabusItem[]
  lastReport: AlignmentReport | null
}

export interface AlignedSegment {
  role: 'concept' | 'example'
  evidence: EvidenceItem
}

export interface AlignedTopicView {
  syllabusItemId: number
  pageRef: string
  topic: string
  verdict: 'must_watch' | 'optional' | 'not_covered'
  relevance: number
  reason: string
  matchedEvidence: EvidenceItem | null
  matchedSegments?: AlignedSegment[]
}

export interface PrereqItem {
  term: string
  sourceType: 'in_course' | 'external'
  explanation: string
  evidence: EvidenceItem | null
}

export interface PrereqTraceResult {
  bvid: string
  currentPartIndex: number
  chunkId: number
  prerequisites: PrereqItem[]
  degraded: boolean
}

export interface AlignmentReport {
  bvid: string
  totalTopics: number
  mustWatchCount: number
  optionalCount: number
  notCoveredCount: number
  courseTotalDurationSec: number
  mustWatchDurationSec: number
  savedPercent: number
  degraded: boolean
  items: AlignedTopicView[]
}

export interface QaResponse {
  query: string
  answer: string
  refused: boolean
  degraded: boolean
  citationValid: boolean
  citations: EvidenceItem[]
  invalidCitations: string[]
  tokensIn: number
  tokensOut: number
  latencyMs: number
  pipeline?: ContextPipelineMetrics
}

export interface QuizQuestion {
  topic: string
  question: string
  expectedPoints: string
  evidenceId: string
  evidenceChunkId: number | null
  timeRange: string
  jumpUrl: string
}

export interface QuizGenerationResult {
  bvid: string
  topic: string
  degraded: boolean
  questions: QuizQuestion[]
}

export interface WeaknessRecord {
  id: number
  courseId: number
  topic: string
  question: string
  userAnswer: string
  expectedPoints: string
  status: 'active' | 'resolved'
  wrongCount: number
  evidenceChunkId: number | null
  jumpUrl: string
  updatedAt: string
}

export interface GradeResult {
  passed: boolean
  score: number
  feedback: string
  degraded: boolean
  recordedWeakness: WeaknessRecord | null
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, init)
  if (!res.ok) {
    const text = await res.text()
    throw new Error(text || `HTTP ${res.status}`)
  }
  return res.json() as Promise<T>
}

export const api = {
  health: () => requestJson<{ status: string; service: string }>('/api/health'),
  listCourses: () => requestJson<CourseSummary[]>('/api/courses'),
  deleteCourse: (bvid: string) =>
    requestJson<{ bvid: string; deleted: boolean }>(`/api/courses/${encodeURIComponent(bvid)}`, {
      method: 'DELETE',
    }),
  updateExamDate: (bvid: string, examDate: string) =>
    requestJson<{ bvid: string; examDate: string; updated: boolean }>(
      `/api/courses/${encodeURIComponent(bvid)}/exam-date`,
      {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ examDate }),
      },
    ),
  getExamOverview: () => requestJson<ExamOverviewResponse>('/api/exam/overview'),
  submitBilibiliUrl: (url: string, courseTitle: string, maxParts = 1) =>
    requestJson<IngestJob>('/api/ingest/bili', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ url, courseTitle, maxParts }),
    }),
  getIngestJob: (jobId: string) => requestJson<IngestJob>(`/api/ingest/jobs/${encodeURIComponent(jobId)}`),
  uploadSrtFile: (params: {
    bvid: string
    courseTitle: string
    partIndex: number
    videoTitle: string
    file: File
  }) => {
    const fd = new FormData()
    fd.append('bvid', params.bvid)
    fd.append('courseTitle', params.courseTitle)
    fd.append('partIndex', String(params.partIndex))
    fd.append('videoTitle', params.videoTitle)
    fd.append('usePolish', 'true')
    fd.append('file', params.file)
    return requestJson<IngestResult>('/api/ingest/srt-file', { method: 'POST', body: fd })
  },
  importSyllabusText: (bvid: string, courseTitle: string, content: string) =>
    requestJson<unknown[]>('/api/syllabus/import', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ bvid, courseTitle, sourceFile: 'manual.md', content }),
    }),
  importSyllabusPdf: (bvid: string, courseTitle: string, file: File) => {
    const fd = new FormData()
    fd.append('bvid', bvid)
    fd.append('courseTitle', courseTitle)
    fd.append('file', file)
    return requestJson<unknown[]>('/api/syllabus/import-pdf', { method: 'POST', body: fd })
  },
  clearSyllabus: (bvid: string) =>
    requestJson<{ status: string }>(`/api/syllabus?bvid=${encodeURIComponent(bvid)}`, { method: 'DELETE' }),
  alignSyllabus: (bvid: string) =>
    requestJson<AlignmentReport>('/api/syllabus/align', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ bvid }),
    }),
  tracePrerequisites: (bvid: string, chunkId: number) =>
    requestJson<PrereqTraceResult>('/api/prereq/trace', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ bvid, chunkId }),
    }),
  getSyllabusState: (bvid: string) =>
    requestJson<SyllabusState>(`/api/syllabus/state?bvid=${encodeURIComponent(bvid)}`),
  askQuestion: (query: string, bvid: string, topK = 3) =>
    requestJson<QaResponse>('/api/qa', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ query, bvid, topK }),
    }),
  getQaHistory: (bvid: string, limit = 20) =>
    requestJson<QaHistoryItem[]>(`/api/qa/history?bvid=${encodeURIComponent(bvid)}&limit=${limit}`),
  generateQuiz: (bvid: string, topic: string, count = 2) =>
    requestJson<QuizGenerationResult>('/api/quiz/generate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ bvid, topic, count }),
    }),
  gradeQuiz: (payload: {
    bvid: string
    topic: string
    question: string
    expectedPoints: string
    userAnswer: string
    evidenceChunkId: number | null
    jumpUrl: string
  }) =>
    requestJson<GradeResult>('/api/quiz/grade', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    }),
  listWeaknesses: (bvid: string, status: 'active' | 'resolved' | 'all' = 'active') =>
    requestJson<WeaknessRecord[]>(`/api/weaknesses?bvid=${encodeURIComponent(bvid)}&status=${status}`),
  resolveWeakness: (id: number) =>
    requestJson<{ id: number; resolved: boolean }>(`/api/weaknesses/${id}/resolve`, { method: 'POST' }),
}

export function formatClock(sec: number): string {
  const s = Math.max(0, Math.floor(sec || 0))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const rem = s % 60
  if (h > 0) {
    return `${h}:${String(m).padStart(2, '0')}:${String(rem).padStart(2, '0')}`
  }
  return `${String(m).padStart(2, '0')}:${String(rem).padStart(2, '0')}`
}

export function formatDuration(sec: number): string {
  const s = Math.max(0, Math.round(sec || 0))
  if (s >= 3600) {
    return `${Math.floor(s / 3600)}小时${Math.floor((s % 3600) / 60)}分`
  }
  if (s >= 60) {
    return `${Math.floor(s / 60)}分${s % 60}秒`
  }
  return `${s}秒`
}
