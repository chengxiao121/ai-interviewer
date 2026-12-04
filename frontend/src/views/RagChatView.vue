<script setup lang="ts">
import { onMounted, ref, watch, nextTick, computed, type Ref } from 'vue'
import { useRoute } from 'vue-router'
import { marked } from 'marked'
import { ragChatSse } from '@/api/rag'
import { listKnowledgeBases } from '@/api/knowledgeBase'
import type { ChatMessage, KnowledgeBaseDto } from '@/types'

/**
 * 知识库问答（RagChat，RAG 回归）——独立于面试的问答入口。
 * 只据知识库片段回答（后端 prompt 护栏），不碰面试会话/评分/报告。
 */
const route = useRoute()

const bases = ref<KnowledgeBaseDto[]>([])
const kbId = ref<number | null>(null)
const sessionId = ref('')
const messages = ref<ChatMessage[]>([])
const input = ref('')
const streaming = ref(false)
const error = ref('')
const scrollRef: Ref<HTMLDivElement | null> = ref(null)
let abortController: AbortController | null = null

onMounted(async () => {
  try {
    bases.value = await listKnowledgeBases()
    // 只列出已向量化的库（PARSED 库无片段，问答无意义）
    const vectorBases = bases.value.filter((b) => b.sourceType === 'VECTOR')
    const queryKb = Number(route.query.kbId)
    if (queryKb && vectorBases.some((b) => b.id === queryKb)) {
      kbId.value = queryKb
    } else if (vectorBases.length > 0) {
      kbId.value = vectorBases[0].id
    }
    sessionId.value = `rag-${Date.now()}`
  } catch (e) {
    error.value = (e as Error).message
  }
})

const availableBases = computed(() => bases.value.filter((b) => b.sourceType === 'VECTOR'))

watch(
  () => messages.value.map((m) => m.content).join(''),
  async () => {
    await nextTick()
    if (scrollRef.value) scrollRef.value.scrollTop = scrollRef.value.scrollHeight
  },
)

function send() {
  const text = input.value.trim()
  if (!text || streaming.value) return
  if (!kbId.value) {
    error.value = '请先创建一个「知识文档」模式的知识库'
    return
  }
  error.value = ''
  messages.value.push({ role: 'user', content: text })
  messages.value.push({ role: 'assistant', content: '' })
  input.value = ''
  streaming.value = true

  const assistantIndex = messages.value.length - 1
  abortController = ragChatSse(
    kbId.value,
    text,
    sessionId.value,
    (chunk) => {
      messages.value[assistantIndex].content += chunk
    },
    () => {
      streaming.value = false
      abortController = null
    },
    (err) => {
      streaming.value = false
      abortController = null
      error.value = err.message
      // 空回答移除，避免留下空白气泡
      if (!messages.value[assistantIndex].content) messages.value.pop()
    },
  )
}

function abort() {
  abortController?.abort()
  abortController = null
  streaming.value = false
}

function reset() {
  abort()
  messages.value = []
  sessionId.value = `rag-${Date.now()}`
  error.value = ''
}

function render(content: string): string {
  return marked.parse(content || '', { async: false, gfm: true, breaks: true }) as string
}
</script>

<template>
  <div class="rag-view">
    <header class="page-head">
      <div class="title-block">
        <p class="eyebrow">RAG · 知识库问答</p>
        <h2>知识问答</h2>
      </div>
      <div class="actions">
        <select v-model="kbId" class="kb-select" :disabled="streaming">
          <option :value="null">选择知识库…</option>
          <option v-for="kb in availableBases" :key="kb.id" :value="kb.id">{{ kb.name }}</option>
        </select>
        <button class="btn" @click="reset">清空对话</button>
      </div>
    </header>
    <div class="page-rule"></div>

    <div v-if="availableBases.length === 0" class="empty">
      <div class="empty-seal">空</div>
      <p class="empty-title">还没有可问答的知识库</p>
      <p class="empty-desc">请先在「知识库」页用<strong>知识文档</strong>模式上传一个库，之后即可在这里提问。</p>
    </div>

    <template v-else>
      <div class="chat-area">
        <div ref="scrollRef" class="messages">
          <div v-if="messages.length === 0" class="welcome">
            <p class="welcome-title">基于知识库的问答</p>
            <p class="welcome-desc">回答只依据所选知识库的内容；库中找不到时会明确告知，不会编造。</p>
          </div>
          <div v-for="(m, i) in messages" :key="i" class="msg" :class="m.role">
            <div class="stamp">{{ m.role === 'user' ? '问' : '答' }}</div>
            <div class="body">
              <div class="meta">{{ m.role === 'user' ? '我 · YOU' : '知识库助手 · RAG' }}</div>
              <!-- eslint-disable-next-line vue/no-v-html -->
              <div v-if="m.content" class="content" v-html="render(m.content)"></div>
              <div v-else-if="streaming && i === messages.length - 1" class="typing">思考中…</div>
            </div>
          </div>
        </div>
        <div v-if="error" class="error-bar"><span class="mark">※</span>{{ error }}</div>
        <div class="input-row">
          <input
            v-model="input"
            class="msg-input"
            type="text"
            placeholder="输入问题，回车发送…"
            :disabled="streaming || !kbId"
            @keyup.enter="send"
          />
          <button v-if="streaming" class="btn ink" @click="abort">停止</button>
          <button v-else class="btn ink" :disabled="!input.trim() || !kbId" @click="send">发送</button>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.rag-view {
  display: flex;
  flex-direction: column;
  height: 100vh;
  flex: 1;
  padding: 24px 32px;
  overflow: hidden;
}
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
}
.eyebrow {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.26em;
  color: var(--cinnabar);
  margin: 0 0 6px;
}
h2 {
  font-size: 22px;
  color: var(--ink-strong);
  margin: 0;
  letter-spacing: 0.04em;
}
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.kb-select {
  padding: 7px 12px;
  border: 1px solid var(--rule);
  border-radius: 8px;
  background: var(--paper);
  color: var(--ink);
  font-size: 12px;
  max-width: 200px;
}
.page-rule {
  height: 1px;
  background: var(--rule);
  margin: 16px 0;
}
.chat-area {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.messages {
  flex: 1;
  overflow-y: auto;
  padding-right: 8px;
}
.welcome {
  margin: 60px auto;
  text-align: center;
  max-width: 480px;
}
.welcome-title {
  font-size: 17px;
  color: var(--ink-strong);
  margin: 0 0 10px;
}
.welcome-desc {
  font-size: 13px;
  color: var(--ink-soft);
  line-height: 1.7;
}
.msg {
  display: flex;
  gap: 12px;
  margin-bottom: 20px;
}
.msg .stamp {
  flex: 0 0 32px;
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 9px;
  background: var(--mint-wash);
  color: var(--mint-deep);
  font-size: 12px;
  font-weight: 700;
}
.msg.user .stamp {
  background: var(--paper-deep);
  color: var(--ink-soft);
}
.msg .body {
  flex: 1;
  min-width: 0;
}
.meta {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.14em;
  color: var(--ink-soft);
  margin-bottom: 6px;
}
.content {
  font-size: 14px;
  line-height: 1.75;
  color: var(--ink);
}
.content :deep(p) { margin: 0 0 8px; }
.content :deep(code) {
  background: var(--paper-deep);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12px;
}
.typing {
  font-size: 13px;
  color: var(--ink-soft);
  font-style: italic;
}
.input-row {
  display: flex;
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid var(--rule);
}
.msg-input {
  flex: 1;
  padding: 10px 14px;
  border: 1px solid var(--rule-strong);
  border-radius: 10px;
  background: var(--paper);
  color: var(--ink);
  font-size: 13px;
}
.btn {
  padding: 8px 16px;
  border: 1px solid var(--rule-strong);
  border-radius: 9px;
  background: var(--paper);
  color: var(--ink);
  font-size: 12px;
  cursor: pointer;
}
.btn.ink {
  background: var(--mint);
  color: #fff;
  border-color: var(--mint);
}
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
.error-bar {
  padding: 8px 12px;
  margin-bottom: 8px;
  border-radius: 8px;
  background: var(--danger-wash);
  color: var(--danger-deep);
  font-size: 12px;
}
.empty {
  margin: 60px auto;
  text-align: center;
}
.empty-seal {
  width: 48px;
  height: 48px;
  margin: 0 auto 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 14px;
  background: var(--mint-wash);
  color: var(--mint-deep);
  font-size: 20px;
}
.empty-title { font-size: 16px; color: var(--ink-strong); margin: 0 0 8px; }
.empty-desc { font-size: 13px; color: var(--ink-soft); line-height: 1.7; }
</style>
