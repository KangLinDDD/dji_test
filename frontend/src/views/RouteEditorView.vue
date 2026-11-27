<template>
  <section class="module-view route-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">ROUTE LIBRARY</span>
        <h1>航线管理</h1>
        <p>航线库与可视化编辑器。列表、重命名与删除由后端 SDK 接口提供，图形的创建与修改在 WaylineEditor 中完成。</p>
      </div>
      <div class="route-header-tools">
        <span class="link-badge" :class="{ warn: Boolean(error) }">
          <span class="link-dot" aria-hidden="true"></span>
          {{ error ? 'SDK 异常' : 'WAYLINE LINK' }}
        </span>
        <button class="ghost-btn" type="button" :disabled="loading" @click="loadWaylines">
          <span aria-hidden="true">↻</span>
          {{ loading ? '读取中…' : '刷新航线库' }}
        </button>
        <button class="primary-btn" type="button" @click="openEditor('create')">
          <span aria-hidden="true">＋</span>
          新建航线
        </button>
      </div>
    </header>

    <div v-if="error" class="console-alert" role="alert">
      <strong>航线库读取失败</strong>
      <span>{{ error }}</span>
      <button type="button" class="ghost-btn" @click="loadWaylines">重试</button>
    </div>

    <div v-if="toast" class="route-toast" role="status">
      <span aria-hidden="true">●</span>
      {{ toast }}
    </div>

    <section class="console-panel route-console" aria-label="航线库列表">
      <div class="tactical-head">
        <div class="tactical-title">
          <span class="rail-tag">WAYLINE LIBRARY</span>
          <h2>航线库</h2>
        </div>
        <div class="tactical-meta">
          <span class="live-chip"><i></i>{{ total }} ROUTES</span>
          <label class="size-field">
            <span>每页</span>
            <select v-model.number="pageSize" @change="reloadFromFirstPage">
              <option :value="10">10</option>
              <option :value="20">20</option>
              <option :value="50">50</option>
            </select>
          </label>
        </div>
      </div>

      <div class="table-wrap">
        <table class="route-table">
          <thead>
            <tr>
              <th scope="col">航线名称</th>
              <th scope="col">类型</th>
              <th scope="col">适配机型</th>
              <th scope="col">大小</th>
              <th scope="col">更新时间</th>
              <th scope="col" class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !items.length">
              <td colspan="6" class="table-empty">
                <span class="empty-pulse" aria-hidden="true"></span>
                正在从 FlightHub SDK 读取航线库…
              </td>
            </tr>
            <tr v-else-if="!items.length">
              <td colspan="6" class="table-empty">
                航线库暂无数据。点击右上角「新建航线」开始规划第一条航线。
              </td>
            </tr>
            <tr v-for="item in items" :key="item.uuid">
              <td>
                <div class="route-name">
                  <strong>{{ item.name || '未命名航线' }}</strong>
                  <span class="mono">{{ item.uuid }}</span>
                </div>
              </td>
              <td>
                <span class="type-chip">{{ describeTypes(item.types) }}</span>
              </td>
              <td class="mono">{{ item.droneType || '—' }}</td>
              <td class="mono">{{ formatSize(item.size) }}</td>
              <td class="mono">{{ formatTime(item.updatedAt) }}</td>
              <td class="col-actions">
                <div class="row-actions">
                  <button type="button" class="mini-btn" @click="openEditor('edit', item)">编辑</button>
                  <button type="button" class="mini-btn" @click="startRename(item)">改名</button>
                  <button type="button" class="mini-btn danger" @click="removeWayline(item)">删除</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <footer class="table-foot">
        <span class="mono">第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条</span>
        <div class="pager">
          <button type="button" class="ghost-btn" :disabled="page <= 1 || loading" @click="gotoPage(page - 1)">
            上一页
          </button>
          <button
            type="button"
            class="ghost-btn"
            :disabled="page >= totalPages || loading"
            @click="gotoPage(page + 1)"
          >
            下一页
          </button>
        </div>
      </footer>
    </section>

    <!-- 图形化航线编辑器 -->
    <div v-if="editor.open" class="editor-overlay" role="dialog" aria-modal="true" aria-label="航线编辑器">
      <iframe
        :key="editor.key"
        :src="editor.src"
        class="editor-frame"
        title="WaylineEditor 航线编辑器"
        allow="fullscreen; clipboard-write"
      ></iframe>
      <button
        type="button"
        class="editor-close"
        title="关闭编辑器"
        aria-label="关闭编辑器"
        @click="closeEditor(false)"
      >
        ✕
      </button>
    </div>

    <!-- 重命名对话框 -->
    <div v-if="rename.open" class="dialog-backdrop" role="presentation" @click.self="cancelRename">
      <div class="dialog-card" role="dialog" aria-modal="true" aria-labelledby="rename-title">
        <h3 id="rename-title">修改航线名称</h3>
        <p class="dialog-sub mono">{{ rename.uuid }}</p>
        <label class="dialog-field">
          <span>新名称</span>
          <input
            ref="renameInput"
            v-model.trim="rename.name"
            type="text"
            maxlength="100"
            placeholder="输入航线名称"
            @keyup.enter="submitRename"
          />
        </label>
        <p v-if="rename.error" class="dialog-error">{{ rename.error }}</p>
        <div class="dialog-actions">
          <button type="button" class="ghost-btn" :disabled="rename.busy" @click="cancelRename">取消</button>
          <button type="button" class="primary-btn" :disabled="rename.busy" @click="submitRename">
            {{ rename.busy ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  deleteWaylines,
  fetchWaylines,
  renameWayline
} from '../api'

const WAYLINE_TYPES = {
  0: '航点航线',
  1: '面状航线',
  2: '立面航线',
  3: '立体航线',
  4: '条带航线',
  7: '对象航线',
  8: '目标检测'
}

const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const error = ref('')
const toast = ref('')
let toastTimer = null

const renameInput = ref(null)

const rename = reactive({
  open: false,
  uuid: '',
  name: '',
  busy: false,
  error: ''
})

const editor = reactive({
  open: false,
  src: '',
  key: 0,
  mode: 'create'
})

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value) || 1))

function describeTypes(types) {
  if (!types || !types.length) return '未标注'
  return types.map((type) => WAYLINE_TYPES[type] || `类型 ${type}`).join(' / ')
}

function formatSize(size) {
  if (!size || size < 0) return '—'
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(2)} MB`
}

function formatTime(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  return date.toLocaleString('zh-CN', { hour12: false })
}

function showToast(message) {
  toast.value = message
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toast.value = ''
    toastTimer = null
  }, 3600)
}

async function loadWaylines() {
  loading.value = true
  error.value = ''
  try {
    const result = await fetchWaylines(page.value, pageSize.value)
    items.value = Array.isArray(result.items) ? result.items : []
    total.value = Number(result.total) || 0
    if (result.page && result.page !== page.value) {
      page.value = result.page
    }
    if (page.value > totalPages.value) {
      page.value = totalPages.value
    }
  } catch (requestError) {
    error.value = requestError.message
  } finally {
    loading.value = false
  }
}

function gotoPage(nextPage) {
  const target = Math.min(Math.max(1, nextPage), totalPages.value)
  if (target === page.value) return
  page.value = target
  loadWaylines()
}

function reloadFromFirstPage() {
  page.value = 1
  loadWaylines()
}

function openEditor(mode, wayline) {
  const params = new URLSearchParams()
  params.set('mode', mode)
  if (mode === 'edit' && wayline) {
    params.set('waylineId', wayline.uuid)
    if (wayline.name) params.set('name', wayline.name)
  }
  editor.mode = mode
  editor.src = `/wayline-editor.html?${params.toString()}`
  editor.key += 1
  editor.open = true
}

function closeEditor(saved) {
  editor.open = false
  editor.src = ''
  if (saved) {
    showToast('航线已保存，航线库已刷新')
    loadWaylines()
  }
}

function startRename(item) {
  rename.open = true
  rename.uuid = item.uuid
  rename.name = item.name || ''
  rename.error = ''
  rename.busy = false
  nextTick(() => {
    if (renameInput.value) {
      renameInput.value.focus()
      renameInput.value.select()
    }
  })
}

function cancelRename() {
  if (rename.busy) return
  rename.open = false
}

async function submitRename() {
  if (rename.busy) return
  const name = rename.name.trim()
  if (!name) {
    rename.error = '航线名称不能为空'
    return
  }
  rename.busy = true
  rename.error = ''
  try {
    await renameWayline(rename.uuid, name)
    rename.open = false
    showToast('航线名称已更新')
    loadWaylines()
  } catch (requestError) {
    rename.error = requestError.message
  } finally {
    rename.busy = false
  }
}

async function removeWayline(item) {
  const label = item.name || item.uuid
  if (!window.confirm(`确定删除航线「${label}」吗？该操作不可撤销。`)) {
    return
  }
  try {
    await deleteWaylines([item.uuid])
    showToast('航线已删除')
    await loadWaylines()
  } catch (requestError) {
    error.value = requestError.message
  }
}

function handleMessage(event) {
  if (event.origin !== window.location.origin) return
  const data = event.data
  if (!data || data.source !== 'skyfalcon-wayline') return
  if (data.type === 'saved') {
    closeEditor(true)
  } else if (data.type === 'close' || data.type === 'closed') {
    closeEditor(false)
  }
}

onMounted(() => {
  window.addEventListener('message', handleMessage)
  loadWaylines()
})

onBeforeUnmount(() => {
  window.removeEventListener('message', handleMessage)
  if (toastTimer) clearTimeout(toastTimer)
})
</script>

<style scoped>
.route-header-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.link-badge {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 6px 11px;
  border: 1px solid rgba(46, 230, 214, 0.32);
  border-radius: 999px;
  background: rgba(46, 230, 214, 0.08);
  color: var(--accent-2);
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.18em;
}

.link-badge.warn {
  border-color: rgba(245, 185, 66, 0.38);
  background: rgba(245, 185, 66, 0.1);
  color: var(--warn);
}

.link-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 8px currentColor;
}

.ghost-btn,
.primary-btn,
.mini-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.18s ease;
  font-size: 12px;
}

.ghost-btn {
  padding: 7px 12px;
  border: 1px solid var(--border);
  background: rgba(13, 23, 40, 0.7);
  color: var(--text-soft);
}

.ghost-btn:hover:not(:disabled) {
  border-color: var(--border-strong);
  color: var(--text);
}

.ghost-btn:disabled,
.primary-btn:disabled,
.mini-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.primary-btn {
  padding: 7px 14px;
  border: 1px solid rgba(74, 168, 255, 0.5);
  background: linear-gradient(180deg, rgba(74, 168, 255, 0.24), rgba(74, 168, 255, 0.12));
  color: #d9ecff;
  font-weight: 600;
}

.primary-btn:hover:not(:disabled) {
  border-color: var(--accent);
  box-shadow: 0 0 18px rgba(74, 168, 255, 0.24);
}

.console-alert {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 11px 14px;
  border: 1px solid rgba(255, 90, 90, 0.36);
  border-radius: 10px;
  background: var(--danger-soft);
  color: #ffc9c9;
  font-size: 12px;
}

.console-alert strong {
  font-size: 12px;
  letter-spacing: 0.06em;
}

.route-toast {
  position: sticky;
  top: calc(var(--topbar-h) + 10px);
  z-index: 12;
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 14px;
  border: 1px solid rgba(46, 230, 214, 0.34);
  border-radius: 999px;
  background: rgba(6, 11, 22, 0.92);
  color: var(--accent-2);
  font-size: 12px;
  backdrop-filter: blur(8px);
}

.rail-tag {
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.2em;
  color: var(--accent-2);
}

.tactical-title h2 {
  margin: 3px 0 0;
  font-size: 16px;
  font-weight: 600;
}

.tactical-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 12px 16px;
  border-bottom: 1px solid rgba(40, 58, 88, 0.7);
  background: linear-gradient(90deg, rgba(74, 168, 255, 0.07), transparent 62%);
}

.tactical-meta {
  display: flex;
  align-items: center;
  gap: 14px;
}

.live-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 9px;
  border: 1px solid rgba(74, 168, 255, 0.3);
  border-radius: 2px;
  background: rgba(74, 168, 255, 0.08);
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 8px;
  font-weight: 600;
  letter-spacing: 0.16em;
  white-space: nowrap;
}

.live-chip i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 8px var(--accent);
}

.size-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--muted);
}

.size-field select {
  padding: 4px 8px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: rgba(9, 17, 31, 0.9);
  color: var(--text);
  font-size: 11px;
}

.route-console {
  min-height: 420px;
}

.table-wrap {
  flex: 1;
  overflow: auto;
}

.route-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.route-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 10px 14px;
  border-bottom: 1px solid rgba(40, 58, 88, 0.85);
  background: rgba(6, 11, 22, 0.96);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.14em;
  text-align: left;
  white-space: nowrap;
}

.route-table tbody td {
  padding: 11px 14px;
  border-bottom: 1px solid rgba(30, 44, 70, 0.55);
  color: var(--text-soft);
  vertical-align: middle;
}

.route-table tbody tr:hover {
  background: rgba(74, 168, 255, 0.05);
}

.mono {
  font-family: var(--font-mono);
  font-size: 10.5px;
  color: var(--muted);
}

.route-name {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 160px;
}

.route-name strong {
  color: var(--text);
  font-size: 12.5px;
  font-weight: 600;
}

.route-name span {
  font-size: 9.5px;
  letter-spacing: 0.02em;
}

.type-chip {
  display: inline-block;
  padding: 3px 8px;
  border: 1px solid rgba(74, 168, 255, 0.28);
  border-radius: 999px;
  background: rgba(74, 168, 255, 0.08);
  color: var(--accent);
  font-size: 10px;
  white-space: nowrap;
}

.col-actions {
  text-align: right;
}

.row-actions {
  display: inline-flex;
  gap: 6px;
  justify-content: flex-end;
}

.mini-btn {
  padding: 4px 9px;
  border: 1px solid rgba(74, 168, 255, 0.26);
  border-radius: 6px;
  background: transparent;
  color: var(--text-soft);
  font-size: 11px;
}

.mini-btn:hover {
  border-color: var(--accent);
  color: var(--text);
}

.mini-btn.danger:hover {
  border-color: rgba(255, 90, 90, 0.6);
  color: #ffb3b3;
}

.table-empty {
  padding: 42px 18px !important;
  text-align: center;
  color: var(--muted);
}

.empty-pulse {
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 9px;
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 10px var(--accent);
  animation: route-pulse 1.6s ease-in-out infinite;
}

@keyframes route-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}

.table-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 16px;
  border-top: 1px solid rgba(40, 58, 88, 0.7);
  background: rgba(6, 11, 22, 0.6);
}

.pager {
  display: flex;
  gap: 8px;
}

.editor-overlay {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: #060b16;
}

.editor-frame {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
}

.editor-close {
  position: absolute;
  top: 16px;
  right: 18px;
  z-index: 5;
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border: 1px solid rgba(74, 168, 255, 0.3);
  border-radius: 9px;
  background: rgba(6, 11, 22, 0.88);
  color: var(--text-soft);
  font-size: 14px;
  cursor: pointer;
  backdrop-filter: blur(8px);
}

.editor-close:hover {
  color: #fff;
  border-color: var(--accent);
}

.dialog-backdrop {
  position: fixed;
  inset: 0;
  z-index: 70;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgba(3, 7, 14, 0.72);
  backdrop-filter: blur(4px);
}

.dialog-card {
  width: min(440px, 100%);
  padding: 22px;
  border: 1px solid var(--border-strong);
  border-radius: 14px;
  background: linear-gradient(180deg, #0b1526, #060b16);
  box-shadow: var(--shadow);
}

.dialog-card h3 {
  margin: 0 0 6px;
  font-size: 16px;
}

.dialog-sub {
  margin: 0 0 16px;
  font-size: 10px;
  color: var(--muted);
  word-break: break-all;
}

.dialog-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 11px;
  color: var(--muted);
}

.dialog-field input {
  padding: 9px 11px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: rgba(9, 17, 31, 0.92);
  color: var(--text);
  font-size: 13px;
  outline: none;
}

.dialog-field input:focus-visible {
  border-color: var(--accent);
}

.dialog-error {
  margin: 10px 0 0;
  color: #ff9a9a;
  font-size: 11px;
}

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 18px;
}

@media (max-width: 900px) {
  .route-table {
    min-width: 760px;
  }

  .table-wrap {
    overflow-x: auto;
  }
}
</style>
