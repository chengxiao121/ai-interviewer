<script setup lang="ts">
import { onMounted, ref, computed } from 'vue'
import { useKnowledgeStore } from '@/stores/knowledge'
import { isAllowedQuestionFile } from '@/api/knowledgeBase'
import type { KnowledgeBaseDto, KnowledgeSourceType } from '@/types'

/**
 * 知识库管理页：
 *   两种建库模式——题目清单（解析成题，面试直接组卷）/ 知识文档（向量化，面试入场时按文档随机生成题）；
 *   列表（按类型分组）/ 删除 / 题目清单预览 / 知识文档入口（知识问答在 RagChat 页）。
 */
const knowledgeStore = useKnowledgeStore()

// ===== 上传新建 =====
const fileInputRef = ref<HTMLInputElement | null>(null)
const pendingFile = ref<File | null>(null)
const kbName = ref('')
const kbDescription = ref('')
const formError = ref('')
const sourceType = ref<KnowledgeSourceType>('PARSED')

onMounted(() => {
  knowledgeStore.loadBases()
})

function onFileChosen(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  formError.value = ''
  if (!file) return
  if (!isAllowedQuestionFile(file)) {
    formError.value = `「${file.name}」不是支持的格式（PDF/DOC/DOCX/TXT/MD）`
    return
  }
  pendingFile.value = file
  // 名称缺省取文件名去扩展名（可改）
  if (!kbName.value.trim()) {
    kbName.value = file.name.replace(/\.(txt|md|markdown|pdf|doc|docx)$/i, '')
  }
}

async function submitCreate() {
  formError.value = ''
  if (!pendingFile.value) {
    formError.value = '请先选择题库文档（PDF/DOC/DOCX/TXT/MD）'
    return
  }
  if (!kbName.value.trim()) {
    formError.value = '请填写知识库名称'
    return
  }
  const result = await knowledgeStore.create(pendingFile.value, kbName.value, kbDescription.value, sourceType.value)
  if (result) {
    // 成功后清空表单，横幅展示解析统计
    pendingFile.value = null
    kbName.value = ''
    kbDescription.value = ''
  }
}

/** 分类分布 → 展示片段："集合 3 · 并发 3 · 未分类 2" */
function distributionLabel(kb: KnowledgeBaseDto): string {
  const entries = Object.entries(kb.categoryDistribution ?? {})
  if (entries.length === 0) return ''
  return entries
    .map(([cat, n]) => `${cat ?? '未分类'} ${n}`)
    .join(' · ')
}

// ===== 删除 =====
const deletingId = ref<number | null>(null)
async function removeKb(kb: KnowledgeBaseDto) {
  if (!window.confirm(`确认删除知识库「${kb.name}」？其下 ${kb.questionCount} 道题将一并删除，此操作不可恢复。`)) {
    return
  }
  deletingId.value = kb.id
  await knowledgeStore.remove(kb.id)
  deletingId.value = null
}

// ===== 题目预览 =====
/** 展开的预览卡片（kbId → true），展开时懒加载题目 */
const expanded = ref<Record<number, boolean>>({})
function togglePreview(kb: KnowledgeBaseDto) {
  expanded.value[kb.id] = !expanded.value[kb.id]
  if (expanded.value[kb.id]) {
    knowledgeStore.loadPreview(kb.id)
  }
}

// 两种库能力不同，列表分开显示：PARSED=题目清单（预览题目），VECTOR=知识文档（知识问答）
// sourceType 为空的存量库按 PARSED 处理（历史库都是题目清单）
const parsedBases = computed(() => knowledgeStore.bases.filter((kb) => kb.sourceType !== 'VECTOR'))
const vectorBases = computed(() => knowledgeStore.bases.filter((kb) => kb.sourceType === 'VECTOR'))
// 题目清单在前、知识文档在后，便于分组标题插入
const sortedBases = computed(() => [...parsedBases.value, ...vectorBases.value])
/** 当前卡片是否是某组的第一个（用来在它前面插入分组标题） */
function isGroupFirst(kb: KnowledgeBaseDto, index: number): boolean {
  const list = sortedBases.value
  if (index === 0) return true
  return list[index - 1].sourceType !== kb.sourceType
}

function fmtDate(iso: string): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso.slice(0, 10)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}
</script>

<template>
  <div class="knowledge-view">
    <header class="page-head">
      <div class="title-block">
        <p class="eyebrow">KNOWLEDGE · 知识库</p>
        <h2>题库管理</h2>
      </div>
      <div class="actions">
        <button class="btn" @click="knowledgeStore.loadBases()" :disabled="knowledgeStore.loading">
          刷新
        </button>
      </div>
    </header>
    <div class="page-rule"></div>

    <div class="table-wrap">
      <!-- 上传新建 -->
      <div class="paper-card upload-card">
        <div class="card-title">上传知识库文档</div>
        <p class="upload-sub">选择建库模式，两种模式互不干扰：<code>题目清单</code>直接解析成题；<code>知识文档</code>向量化后由 LLM 生成题目。</p>
        <div class="mode-switch">
          <button
            class="mode-btn"
            :class="{ active: sourceType === 'PARSED' }"
            @click="sourceType = 'PARSED'"
          >
            <strong>题目清单</strong>
            <small>【考点】+【参考答案】格式，解析即入库</small>
          </button>
          <button
            class="mode-btn"
            :class="{ active: sourceType === 'VECTOR' }"
            @click="sourceType = 'VECTOR'"
          >
            <strong>知识文档</strong>
            <small>整段知识文本，向量化后可 RAG 问答与 LLM 生成题目</small>
          </button>
        </div>
        <div class="upload-form">
          <button class="upload-btn" :disabled="knowledgeStore.creating" @click="fileInputRef?.click()">
            {{ pendingFile ? `✓ 已选择：${pendingFile.name}` : '＋ 选择题库文档（PDF/Word/txt/md）' }}
          </button>
          <input ref="fileInputRef" type="file" accept=".txt,.md,.markdown,.pdf,.doc,.docx" hidden @change="onFileChosen" />
          <input v-model="kbName" class="name-input" type="text" placeholder="知识库名称（必填，不可与已有库重名）" maxlength="64" />
          <input v-model="kbDescription" class="desc-input" type="text" placeholder="描述（可选，备注这个库考什么）" maxlength="255" />
          <button class="btn ink" :disabled="knowledgeStore.creating || !pendingFile || !kbName.trim()" @click="submitCreate">
            {{ knowledgeStore.creating ? '解析入库中…' : '创建知识库' }}
          </button>
        </div>
        <p v-if="formError" class="form-err">{{ formError }}</p>
      </div>

      <!-- 创建结果横幅 -->
      <div v-if="knowledgeStore.lastCreated" class="create-result">
        <span class="mark">✓</span>
        知识库「{{ knowledgeStore.lastCreated.knowledgeBase.name }}」创建成功<template v-if="sourceType === 'PARSED'">：解析出
        {{ knowledgeStore.lastCreated.parsedCount }} 道题<template v-if="knowledgeStore.lastCreated.skippedCount > 0">
          ，另有 {{ knowledgeStore.lastCreated.skippedCount }} 道因缺【参考答案】被跳过</template></template><template v-else>：文档已向量化，可在下方生成题目或去「知识问答」提问</template>。
      </div>

      <div v-if="knowledgeStore.error" class="error-bar">
        <span class="mark">※</span>{{ knowledgeStore.error }}
      </div>

      <!-- 列表 -->
      <div v-if="knowledgeStore.loading && knowledgeStore.bases.length === 0" class="loading">加载中…</div>

      <!-- 空状态引导：入场页的选择器与这里共用"先有库才有题库面试"的前提 -->
      <div v-else-if="knowledgeStore.bases.length === 0" class="empty">
        <div class="empty-seal">空</div>
        <p class="empty-title">还没有知识库</p>
        <p class="empty-desc">在上方上传一个「【考点】+【参考答案】」格式的题库文档（PDF/Word/txt/md），<br />创建后即可在面试入场时选择它进行背题自检。</p>
      </div>

      <div v-else class="kb-list">
        <template v-for="(kb, i) in sortedBases" :key="kb.id">
          <div v-if="isGroupFirst(kb, i)" class="kb-group-title">
            <span class="group-mark">{{ kb.sourceType === 'VECTOR' ? '文' : '题' }}</span>
            {{ kb.sourceType === 'VECTOR' ? '知识文档 · 用于知识问答与 AI 生成题目' : '题目清单 · 用于知识库面试组卷' }}
          </div>
          <div class="paper-card kb-card">
          <div class="kb-head">
            <span class="kb-badge" :class="{ vector: kb.sourceType === 'VECTOR' }">{{ kb.sourceType === 'VECTOR' ? '文档' : '题库' }}</span>
            <span class="kb-name" :title="kb.name">{{ kb.name }}</span>
            <span class="kb-count">{{ kb.sourceType === 'VECTOR' ? `${kb.chunkCount ?? 0} 块` : `${kb.questionCount} 题` }}</span>
            <span class="kb-actions">
              <!-- 仅知识文档有知识问答；题目清单没有向量片段，问答无意义 -->
              <RouterLink v-if="kb.sourceType === 'VECTOR'" :to="{ name: 'rag', query: { kbId: String(kb.id) } }" class="btn small">知识问答</RouterLink>
              <!-- 仅题目清单有题目预览；知识文档在模拟面试入场时按文档随机生成 -->
              <button v-if="kb.sourceType !== 'VECTOR'" class="btn small" @click="togglePreview(kb)">
                {{ expanded[kb.id] ? '收起题目' : '预览题目' }}
              </button>
              <button class="btn small danger" :disabled="deletingId === kb.id" @click="removeKb(kb)">
                {{ deletingId === kb.id ? '删除中…' : '删除' }}
              </button>
            </span>
          </div>
          <div class="kb-meta">
            <span v-if="kb.description" class="kb-desc" :title="kb.description">{{ kb.description }}</span>
            <span v-if="kb.sourceType === 'VECTOR'" class="kb-dist">已向量化 {{ kb.chunkCount ?? 0 }} 块 · 面试时随机出题</span>
            <span v-if="distributionLabel(kb)" class="kb-dist">{{ distributionLabel(kb) }}</span>
            <span class="kb-src">
              {{ kb.sourceFileName ?? '未知来源' }} · {{ fmtDate(kb.createdAt) }}
            </span>
          </div>

          <!-- 题目预览（懒加载，前 20 道） -->
          <div v-if="expanded[kb.id]" class="preview-box">
            <div v-if="!knowledgeStore.previews[kb.id]" class="loading">加载题目中…</div>
            <ol v-else class="preview-list">
              <li v-for="q in knowledgeStore.previews[kb.id]" :key="q.seq" class="preview-item">
                <div class="q-stem">
                  <span class="q-seq">{{ q.seq }}</span>
                  <span v-if="q.category" class="q-cat">{{ q.category }}</span>
                  <span class="q-text">{{ q.stem }}</span>
                </div>
                <div class="q-answer" :title="q.referenceAnswer">参考答案：{{ q.referenceAnswer }}</div>
              </li>
            </ol>
          </div>
          </div>
        </template>
      </div>

      <div class="tip">
        <div class="tip-title">备注 · REMARKS</div>
        <p>
          题库面试（背题自检）在「模拟面试」入场时选择模式「知识库面试」并指定题库与题数；
          组卷从该库随机抽题，每场面试一张固定卷子。删除知识库不影响历史面试与报告。
        </p>
      </div>
    </div>
  </div>
</template>

<style scoped>
.knowledge-view {
  display: flex;
  flex-direction: column;
  height: 100vh;
  flex: 1;
  min-width: 0;
  position: relative;
  z-index: 1;
}
.table-wrap {
  flex: 1;
  overflow: auto;
  padding: 24px 32px 20px;
}
.create-result,
.error-bar {
  max-width: 960px;
  margin: 0 0 14px;
  padding: 11px 16px;
  border-radius: 4px;
  font-size: 13.5px;
  letter-spacing: 0.02em;
}
.create-result {
  background: var(--green-wash);
  border-left: 3px solid var(--green);
  color: var(--green);
}
.error-bar {
  background: var(--danger-wash);
  border-left: 3px solid var(--danger);
  color: var(--danger-deep);
}
.create-result .mark,
.error-bar .mark {
  margin-right: 10px;
  font-weight: 700;
}

.paper-card {
  max-width: 960px;
  background: var(--paper-raise);
  border: 1px solid var(--rule);
  border-radius: 14px;
  overflow: hidden;
  box-shadow: 0 3px 14px rgba(31, 40, 35, 0.06);
}

/* 上传表单 */
.upload-card {
  padding: 16px 20px;
  margin-bottom: 16px;
}
.card-title {
  font-family: var(--serif);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--ink-strong);
}
.upload-sub {
  margin: 8px 0 12px;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--ink-soft);
}
.upload-sub code {
  font-family: var(--mono);
  font-size: 11.5px;
  background: var(--paper-deep);
  padding: 1px 6px;
  border-radius: 4px;
  color: var(--cinnabar-deep);
}
.upload-form {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.upload-btn {
  appearance: none;
  padding: 8px 14px;
  font-size: 13px;
  letter-spacing: 0.05em;
  color: var(--ink);
  background: var(--paper-deep);
  border: 1.5px dashed var(--rule-strong);
  border-radius: 4px;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease;
}
.upload-btn:hover:not(:disabled) {
  border-color: var(--cinnabar);
  color: var(--cinnabar);
}
.name-input,
.desc-input {
  padding: 8px 12px;
  font-size: 13px;
  font-family: var(--sans);
  color: var(--ink-strong);
  background: var(--paper-deep);
  border: 1.5px solid var(--rule-strong);
  border-radius: 4px;
  outline: none;
  transition: border-color 0.15s ease;
}
.name-input {
  flex: 0 1 240px;
}
.desc-input {
  flex: 1 1 220px;
}
.name-input:focus,
.desc-input:focus {
  border-color: var(--cinnabar);
}
.form-err {
  margin: 10px 0 0;
  font-size: 12.5px;
  color: var(--danger-deep);
}

/* 列表 */
.kb-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.kb-group-title {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 10px;
  font-family: var(--sans);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.05em;
  color: var(--ink);
}
.kb-group-title .group-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  font-family: var(--serif);
  font-size: 12px;
  color: #fff;
  background: var(--cinnabar);
  border-radius: 5px;
}
.kb-card {
  padding: 14px 20px;
}
.kb-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.kb-badge {
  font-family: var(--mono);
  font-size: 8.5px;
  letter-spacing: 0.14em;
  color: var(--cinnabar);
  border: 1px solid var(--cinnabar);
  border-radius: 3px;
  padding: 1px 5px;
  flex-shrink: 0;
}
.kb-badge.vector {
  color: var(--ink-blue);
  border-color: var(--ink-blue);
}
.kb-name {
  font-family: var(--serif);
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.06em;
  color: var(--ink-strong);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.kb-count {
  font-family: var(--mono);
  font-size: 11.5px;
  color: var(--mint-deep);
  flex-shrink: 0;
}
.kb-actions {
  margin-left: auto;
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}
.kb-meta {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--ink-soft);
  letter-spacing: 0.02em;
}
.kb-desc {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 300px;
}
.kb-dist {
  color: var(--ink-blue);
}
.kb-src {
  margin-left: auto;
  font-family: var(--mono);
  font-size: 10.5px;
  flex-shrink: 0;
}

/* 题目预览 */
.preview-box {
  margin-top: 12px;
  border-top: 1px dashed var(--rule-strong);
  padding-top: 10px;
}
.preview-list {
  margin: 0;
  padding: 0 0 0 4px;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.preview-item {
  font-size: 12.5px;
  line-height: 1.65;
}
.q-stem {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.q-seq {
  font-family: var(--mono);
  font-size: 10.5px;
  color: var(--ink-soft);
  flex-shrink: 0;
}
.q-cat {
  font-family: var(--mono);
  font-size: 9.5px;
  color: var(--ink-blue);
  border: 1px solid var(--ink-blue);
  border-radius: 3px;
  padding: 0 5px;
  flex-shrink: 0;
}
.q-text {
  color: var(--ink);
  font-family: var(--kai);
}
.q-answer {
  margin-top: 2px;
  padding-left: 26px;
  color: var(--ink-soft);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

/* 空状态引导 */
.empty {
  max-width: 960px;
  padding: 48px 24px;
  text-align: center;
  background: var(--paper-raise);
  border: 1.5px dashed var(--rule-strong);
  border-radius: 14px;
}
.empty-seal {
  width: 48px;
  height: 48px;
  margin: 0 auto 14px;
  font-family: var(--serif);
  font-size: 24px;
  font-weight: 600;
  color: var(--ink-soft);
  border: 1.5px dashed var(--rule-strong);
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.empty-title {
  margin: 0;
  font-family: var(--serif);
  font-size: 17px;
  letter-spacing: 0.12em;
  color: var(--ink);
}
.empty-desc {
  margin: 10px 0 0;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--ink-soft);
}

.loading,
.or {
  font-size: 12.5px;
  color: var(--ink-soft);
  letter-spacing: 0.08em;
  margin: 6px 0;
}

.btn.small {
  padding: 4px 12px;
  font-size: 12px;
}
.btn.danger {
  color: var(--danger-deep);
  border-color: var(--danger);
}
.btn.danger:hover:not(:disabled) {
  background: var(--danger-wash);
}

.tip {
  max-width: 960px;
  margin-top: 18px;
  padding: 14px 18px;
  border: 1px dashed var(--rule-strong);
  border-radius: 12px;
  color: var(--ink-soft);
  font-size: 13px;
  line-height: 1.7;
}
.tip-title {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.26em;
  color: var(--cinnabar);
  margin-bottom: 6px;
}

/* ===== RAG 回归：建库模式选择 + LLM 生成/草稿确认 ===== */
.mode-switch {
  display: flex;
  gap: 10px;
  margin: 10px 0 14px;
}
.mode-btn {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--rule);
  border-radius: 10px;
  background: var(--paper);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.18s ease, background 0.18s ease;
}
.mode-btn strong {
  font-size: 13px;
  color: var(--ink-strong);
}
.mode-btn small {
  font-size: 11px;
  color: var(--ink-soft);
  line-height: 1.5;
}
.mode-btn:hover {
  border-color: var(--mint);
}
.mode-btn.active {
  border-color: var(--mint);
  background: var(--mint-wash);
}
.mode-btn.active strong {
  color: var(--mint-deep);
}

.rag-panel {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px dashed var(--rule);
}
.rag-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.rag-head strong {
  font-size: 13px;
  color: var(--ink-strong);
}
.rag-chunks {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-soft);
}
.rag-form {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.gen-input, .gen-focus {
  padding: 6px 10px;
  border: 1px solid var(--rule);
  border-radius: 8px;
  background: var(--paper);
  color: var(--ink);
  font-size: 12px;
}
.gen-input { width: 130px; }
.gen-focus { flex: 1; min-width: 160px; }

.draft-box {
  margin-top: 12px;
  padding: 12px;
  background: var(--paper-deep);
  border-radius: 10px;
  max-height: 420px;
  overflow-y: auto;
}
.draft-toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}
.draft-item {
  padding: 10px 0;
  border-top: 1px solid var(--rule);
}
.draft-stem {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 4px;
}
.q-diff {
  font-family: var(--mono);
  font-size: 9px;
  padding: 1px 5px;
  border-radius: 5px;
  border: 1px solid var(--rule-strong);
  color: var(--ink-soft);
}
.q-diff.diff-easy { color: var(--mint-deep); border-color: var(--mint); }
.q-diff.diff-hard { color: var(--danger-deep); border-color: var(--danger); }
.q-extra {
  font-size: 11px;
  color: var(--ink-soft);
  line-height: 1.6;
  margin-top: 2px;
}
.draft-actions {
  display: flex;
  gap: 8px;
  margin-top: 6px;
}
</style>
