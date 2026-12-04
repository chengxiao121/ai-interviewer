// RAG 能力 API（回归）：知识库问答 SSE + 从文档生成题目 + 草稿确认。
// 与面试 API 完全分离：问答走 /api/rag/chat，不碰面试会话/评分/报告。

import { postSse } from '@/utils/sse'
import { BASE } from './request'
import type { GenerateQuestionsResult, GeneratedQuestionDto } from '@/types'

/** 知识库问答（SSE 流式）：返回 AbortController 可中断 */
export function ragChatSse(
  kbId: number,
  message: string,
  sessionId: string,
  onChunk: (text: string) => void,
  onDone?: () => void,
  onError?: (err: Error) => void,
): AbortController {
  return postSse({
    url: `${BASE}/rag/chat`,
    body: { kbId, message, sessionId },
    onChunk,
    onDone,
    onError,
  })
}

/** 从知识文档生成题目（同步，落 DRAFT） */
export async function generateQuestions(
  kbId: number,
  count: number,
  focus?: string,
): Promise<GenerateQuestionsResult> {
  const resp = await fetch(`${BASE}/rag/generate`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ kbId, count, focus: focus || undefined }),
  })
  if (!resp.ok) {
    let detail = `HTTP ${resp.status}`
    try {
      const parsed = (await resp.json()) as { message?: string }
      detail = parsed.message || detail
    } catch {
      /* 非 JSON 错误体，用状态码兜底 */
    }
    throw new Error(detail)
  }
  return (await resp.json()) as GenerateQuestionsResult
}

/** 草稿题列表（供预览确认） */
export async function listDrafts(kbId: number): Promise<GeneratedQuestionDto[]> {
  const resp = await fetch(`${BASE}/knowledge-bases/${kbId}/drafts`)
  if (!resp.ok) throw new Error(`加载草稿失败（HTTP ${resp.status}）`)
  return (await resp.json()) as GeneratedQuestionDto[]
}

/** 启用草稿（ids 为空 = 全部启用）：返回启用数量 */
export async function enableDrafts(kbId: number, ids?: number[]): Promise<number> {
  const resp = await fetch(`${BASE}/knowledge-bases/${kbId}/drafts/enable`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids: ids ?? null }),
  })
  if (!resp.ok) throw new Error(`启用草稿失败（HTTP ${resp.status}）`)
  return (await resp.json()) as number
}

/** 丢弃草稿（ids 为空 = 全部丢弃）：返回丢弃数量 */
export async function discardDrafts(kbId: number, ids?: number[]): Promise<number> {
  const resp = await fetch(`${BASE}/knowledge-bases/${kbId}/drafts/discard`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids: ids ?? null }),
  })
  if (!resp.ok) throw new Error(`丢弃草稿失败（HTTP ${resp.status}）`)
  return (await resp.json()) as number
}
