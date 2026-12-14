import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { chatSse, beginSse } from '@/api/assistant'
import { getInterviewSession, finishInterviewSession } from '@/api/interview'
import type { ChatMessage, HistoryMessageDto, InterviewMode, SessionStatus } from '@/types'

/** 入场信息：首轮发送时随消息带给后端（落绑定 interview_session） */
export interface InterviewEntry {
  candidateName: string
  /** 面试模式（阶段 12）：MATERIAL=资料面试 / KNOWLEDGE=知识库面试 */
  mode: InterviewMode
  /** 资料模式的资料 id（KNOWLEDGE 模式为空数组） */
  materialIds: string[]
  /** 资料模式的资料名（首轮气泡 📎 前缀展示用） */
  materialNames: string[]
  /** 知识库模式：绑定题库 id 与名称（气泡 📚 前缀展示用） */
  kbId?: number
  kbName?: string
  /** 知识库模式：组卷题数（缺省由后端取 5） */
  questionCount?: number
}

/**
 * 聊天 store：当前会话、消息列表、流式状态、入场状态。
 * 唯一状态来源，view 只消费和派发 action。
 */
export const useChatStore = defineStore('chat', () => {
/** 当前会话 id（初始即生成新 UUID：入场绑定制下 "default" 固定会话会永久占用候选人身份） */
const sessionId = ref<string>(generateSessionId())
  /** 当前会话消息列表 */
  const messages = ref<ChatMessage[]>([])
  /** 是否正在生成 */
  const streaming = ref(false)
  /** 当前 SSE 控制器（用于中断） */
  let controller: AbortController | null = null
  /** 最近一次错误 */
  const error = ref<string>('')

  // ===== 入场状态（阶段 8：简历必传，入场信息随首轮消息落库绑定）=====
  /** 当前会话是否还需要入场（新会话默认需要；已绑定/已有历史消息的会话不需要） */
  const entryNeeded = ref(true)
  /** 当前会话候选人姓名（展示用，入场时填写或从绑定恢复） */
  const candidateName = ref('')

  // ===== 会话生命周期（阶段 11：结束后不出题、报告才可看）=====
  /** 当前会话状态（'' = 未知/未入场；绑定恢复或结束时更新） */
  const sessionStatus = ref<SessionStatus | ''>('')
  // ===== 会话模式（阶段 12：头部标签展示，不可切换）=====
  /** 当前会话模式（'' = 未知/未入场） */
  const sessionMode = ref<InterviewMode | ''>('')

  // ===== 简历库预选（简历库页选简历 → 入场表单带入）=====
  /** 从简历库选中的简历；EntryForm 挂载时读它预选，消费后由 EntryForm 清空 */
  const presetResume = ref<{ id: string; fileName: string } | null>(null)
  function setPresetResume(id: string, fileName: string) {
    presetResume.value = { id, fileName }
  }
  function consumePresetResume() {
    const preset = presetResume.value
    presetResume.value = null
    return preset
  }
  /** 从简历库开新面试：无条件新建会话（那是全新一场，不续当前会话） */
  function startFreshSession() {
    newSession()
  }

  /** 是否可发送 */
  const canSend = computed(() => !streaming.value && !entryNeeded.value)

  /** 切换会话并载入历史（历史来自后端，role 为 USER/ASSISTANT） */
  function loadHistory(sessionIdVal: string, history: HistoryMessageDto[]) {
    sessionId.value = sessionIdVal
    messages.value = history.map(normalizeMessage)
    error.value = ''
    // 有历史消息的会话一定已入场（简历必传是服务端强制的）
    entryNeeded.value = false
  }

  /**
   * 查询会话绑定并恢复入场状态（刷新页面/切换会话后调用）：
   * 有绑定 → 恢复候选人展示、不需要入场；无绑定 → 需要重新入场。
   */
  async function applyBinding(sessionIdVal: string) {
    const dto = await getInterviewSession(sessionIdVal)
    if (dto) {
      candidateName.value = dto.candidateId
      entryNeeded.value = false
      sessionStatus.value = dto.status
      sessionMode.value = dto.mode
    } else {
      candidateName.value = ''
      entryNeeded.value = true
      sessionStatus.value = ''
      sessionMode.value = ''
    }
  }

  /**
   * 结束面试（阶段 11）：调 finish 接口（幂等）→ 本地状态置 FINISHED。
   * 结束后：报告按钮解锁、面试官不再出题（后端注入已结束提示）、头部状态更新。
   * 抛错时调用方（ChatView）负责 toast/提示——这里只管状态。
   */
  async function finishInterview() {
    const dto = await finishInterviewSession(sessionId.value)
    sessionStatus.value = dto.status
  }

  /** 新建会话：生成 UUID，清空消息与入场状态 */
  function newSession() {
    if (streaming.value) abort()
    sessionId.value = generateSessionId()
    messages.value = []
    error.value = ''
    entryNeeded.value = true
    candidateName.value = ''
    sessionStatus.value = ''
    sessionMode.value = ''
  }

  /**
   * 完成入场（EntryForm 提交）：调 begin 接口一次性完成绑定 + 首题，流式输出。
   * 成功后 sessionId 已在后端落绑定，后续 send 只带 sessionId（不带入场信息）。
   */
  function startInterview(setup: InterviewEntry) {
    candidateName.value = setup.candidateName
    entryNeeded.value = false
    sessionMode.value = setup.mode
    error.value = ''

    // 面试官开场：一条 assistant 占位消息，首题流到了就填充
    const assistantMsg = ref<ChatMessage>({ role: 'assistant', content: '' })
    messages.value.push(assistantMsg.value)
    streaming.value = true

    controller = beginSse(
      {
        sessionId: sessionId.value,
        candidateName: setup.candidateName,
        mode: setup.mode,
        materialIds: setup.materialIds,
        kbId: setup.kbId,
        questionCount: setup.questionCount,
      },
      (chunk) => {
        const last = messages.value[messages.value.length - 1]
        if (last && last.role === 'assistant') last.content += chunk
      },
      () => {
        streaming.value = false
        controller = null
      },
      (err) => {
        streaming.value = false
        controller = null
        error.value = err.message
        // 首题流失败：移除空占位；入场信息保留，界面回到入场态可重试
        const last = messages.value[messages.value.length - 1]
        if (last && last.role === 'assistant' && last.content === '') {
          messages.value.pop()
        }
        entryNeeded.value = true
      },
    )
  }

  /**
   * 发送消息：推入 user 消息后流式追加 assistant 消息。
   * 入场已由 begin 完成，本处只发普通对话（无需携带入场信息）。
   * @param text 消息文本
   */
  function send(text: string) {
    const content = text.trim()
    if (!content || streaming.value || entryNeeded.value) return

    messages.value.push({ role: 'user', content })
    const assistantMsg = ref<ChatMessage>({ role: 'assistant', content: '' })
    messages.value.push(assistantMsg.value)

    streaming.value = true
    error.value = ''

    controller = chatSse(
      content,
      sessionId.value,
      (chunk) => {
        const last = messages.value[messages.value.length - 1]
        if (last && last.role === 'assistant') {
          last.content += chunk
        }
      },
      () => {
        streaming.value = false
        controller = null
      },
      (err) => {
        streaming.value = false
        controller = null
        error.value = err.message
        const last = messages.value[messages.value.length - 1]
        if (last && last.role === 'assistant' && last.content === '') {
          messages.value.pop()
        }
      },
    )
  }

  /** 中断当前生成 */
  function abort() {
    if (controller) {
      controller.abort()
      controller = null
    }
    streaming.value = false
  }

  return {
    sessionId,
    messages,
    streaming,
    error,
    canSend,
    entryNeeded,
    candidateName,
    sessionStatus,
    sessionMode,
    presetResume,
    setPresetResume,
    consumePresetResume,
    startFreshSession,
    loadHistory,
    applyBinding,
    finishInterview,
    newSession,
    startInterview,
    send,
    abort,
  }
})

/** 后端 role（USER/ASSISTANT）→ 前端 role（user/assistant） */
function normalizeMessage(m: HistoryMessageDto): ChatMessage {
  const role = m.role?.toUpperCase() === 'USER' ? 'user' : 'assistant'
  return { role, content: m.content }
}

/** 生成会话 id */
function generateSessionId(): string {
  if (typeof crypto !== 'undefined' && crypto.randomUUID) {
    return crypto.randomUUID()
  }
  return 'sess-' + Date.now() + '-' + Math.random().toString(36).slice(2, 8)
}
