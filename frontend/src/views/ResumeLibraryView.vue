<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useChatStore } from '@/stores/chat'
import { listResumes, uploadMaterial, deleteResume, isAllowedMaterialFile } from '@/api/materials'
import type { ResumeMeta } from '@/types'

/**
 * 简历库独立页：集中管理历史简历（列表 / 上传 / 删除 / 用这份开始面试）。
 * 上传即分析——传完后台立即跑简历分析官，画像按资料归属落库，跨会话复用。
 */
const router = useRouter()
const chatStore = useChatStore()

const resumes = ref<ResumeMeta[]>([])
const loading = ref(true)
const loadError = ref('')
const resumeFileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const uploadError = ref('')
const dedupHint = ref('')
const deleting = ref<string | null>(null)
const rowError = ref<Record<string, string>>({})

onMounted(loadList)

async function loadList() {
  loading.value = true
  loadError.value = ''
  try {
    resumes.value = await listResumes()
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : String(err)
  } finally {
    loading.value = false
  }
}

async function onFileChosen(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  uploadError.value = ''
  dedupHint.value = ''
  if (!isAllowedMaterialFile(file)) {
    uploadError.value = `「${file.name}」不是支持的格式（PDF/DOC/DOCX/TXT/MD）`
    return
  }
  uploading.value = true
  try {
    const result = await uploadMaterial(file, 'RESUME')
    dedupHint.value = result.duplicated
      ? `库中已有内容相同的简历，已复用该份（文件名记为「${result.fileName}」）`
      : `「${result.fileName}」已上传，后台正在分析，稍后面试可直接出题`
    await loadList()
  } catch (err) {
    uploadError.value = err instanceof Error ? err.message : String(err)
  } finally {
    uploading.value = false
  }
}

async function remove(meta: ResumeMeta) {
  if (!window.confirm(`确定删除简历「${meta.fileName}」吗？此操作不可恢复。`)) return
  deleting.value = meta.materialId
  rowError.value = { ...rowError.value, [meta.materialId]: '' }
  try {
    await deleteResume(meta.materialId)
    await loadList()
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err)
    rowError.value = { ...rowError.value, [meta.materialId]: msg.includes('400') ? '该简历已被面试会话使用，无法删除' : msg }
  } finally {
    deleting.value = null
  }
}

/** 用这份简历开始面试：带回入场表单预选，跳到模拟面试页 */
function useForInterview(meta: ResumeMeta) {
  chatStore.startFreshSession()
  chatStore.setPresetResume(meta.materialId, meta.fileName)
  router.push('/chat')
}
</script>

<template>
  <div class="resume-library">
    <header class="page-head">
      <div class="title-block">
        <p class="eyebrow">LIBRARY · 资料管理</p>
        <h2>简历库</h2>
      </div>
      <button class="upload-top" :disabled="uploading" @click="resumeFileInput?.click()">
        {{ uploading ? '上传分析中…' : '＋ 上传简历' }}
      </button>
      <input ref="resumeFileInput" type="file" accept=".txt,.md,.markdown,.pdf,.doc,.docx" hidden @change="onFileChosen" />
    </header>
    <div class="page-rule"></div>

    <div class="body">
      <p class="intro">上传后系统立即在后台分析简历，画像按简历保存——换一场面试也无需重复分析。</p>
      <p v-if="dedupHint" class="hint-line">{{ dedupHint }}</p>
      <p v-if="uploadError" class="err">{{ uploadError }}</p>
      <p v-if="loadError" class="err">{{ loadError }}</p>

      <div v-if="loading" class="state">读取简历库中…</div>
      <div v-else-if="resumes.length === 0" class="state empty">
        还没有简历，点右上角「＋ 上传简历」添加第一份。
      </div>
      <div v-else class="list">
        <div v-for="meta in resumes" :key="meta.materialId" class="card">
          <div class="card-main">
            <span class="badge">简历</span>
            <div class="card-info">
              <div class="file-name">{{ meta.fileName }}</div>
              <div class="meta-line">{{ meta.charCount }} 字 · {{ meta.createdAt.slice(0, 10) }}</div>
              <div v-if="rowError[meta.materialId]" class="row-err">{{ rowError[meta.materialId] }}</div>
            </div>
          </div>
          <div class="actions">
            <button class="btn-use" @click="useForInterview(meta)">用这份开始面试</button>
            <button class="btn-del" :disabled="deleting === meta.materialId" @click="remove(meta)">
              {{ deleting === meta.materialId ? '删除中…' : '删除' }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.resume-library {
  display: flex;
  flex-direction: column;
  height: 100vh;
  flex: 1;
  min-width: 0;
}
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  padding: 28px 48px 18px;
}
.eyebrow {
  margin: 0 0 6px;
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.2em;
  color: var(--ink-soft);
}
.title-block h2 {
  margin: 0;
  font-family: var(--serif);
  font-size: 26px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: var(--ink-strong);
}
.upload-top {
  appearance: none;
  padding: 9px 18px;
  font-family: var(--sans);
  font-size: 13px;
  color: #fff;
  background: var(--cinnabar);
  border: none;
  border-radius: 10px;
  cursor: pointer;
}
.upload-top:disabled { opacity: 0.6; cursor: wait; }
.page-rule { height: 1px; background: var(--rule); margin: 0 48px; }
.body { flex: 1; overflow-y: auto; padding: 24px 48px 48px; }
.intro { margin: 0 0 20px; font-size: 13px; color: var(--ink-soft); }
.hint-line { margin: 0 0 16px; font-size: 12.5px; color: var(--ink-blue); }
.err { margin: 0 0 16px; font-size: 12.5px; color: var(--danger-deep); }
.state { padding: 40px 0; text-align: center; font-size: 13px; color: var(--ink-soft); }
.state.empty { border: 1.5px dashed var(--rule-strong); border-radius: 12px; }
.list { display: flex; flex-direction: column; gap: 12px; max-width: 860px; }
.card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  background: var(--paper-raise);
  border: 1px solid var(--rule);
  border-radius: 12px;
}
.card-main { display: flex; align-items: center; gap: 14px; min-width: 0; }
.badge {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.14em;
  color: var(--ink-blue);
  border: 1px solid var(--ink-blue);
  border-radius: 3px;
  padding: 3px 7px;
  flex-shrink: 0;
}
.card-info { min-width: 0; }
.file-name { font-family: var(--kai); font-size: 15px; color: var(--ink); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.meta-line { margin-top: 4px; font-family: var(--mono); font-size: 11px; color: var(--ink-soft); }
.row-err { margin-top: 4px; font-size: 11.5px; color: var(--danger-deep); }
.actions { display: flex; gap: 8px; flex-shrink: 0; }
.btn-use {
  appearance: none;
  padding: 7px 14px;
  font-size: 12.5px;
  color: var(--mint-deep);
  background: var(--mint-wash);
  border: 1px solid var(--mint);
  border-radius: 8px;
  cursor: pointer;
}
.btn-use:hover { background: var(--mint); color: #fff; }
.btn-del {
  appearance: none;
  padding: 7px 12px;
  font-size: 12.5px;
  color: var(--ink-soft);
  background: transparent;
  border: 1px solid var(--rule-strong);
  border-radius: 8px;
  cursor: pointer;
}
.btn-del:hover:not(:disabled) { color: var(--cinnabar); border-color: var(--cinnabar); }
.btn-del:disabled { opacity: 0.5; cursor: wait; }
</style>
