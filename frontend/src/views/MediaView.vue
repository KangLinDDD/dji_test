<template>
  <section class="module-view media-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">MEDIA LIBRARY</span>
        <h1>媒体库</h1>
        <p>
          航拍照片与视频统一归档。列表、预览地址与删除均通过 FlightHub SDK 媒体服务读取，
          支持按设备与类型筛选、游标翻页、下载与批量删除。
        </p>
      </div>
      <div class="media-header-tools">
        <span class="link-badge" :class="{ warn: Boolean(error) }">
          <span class="link-dot" aria-hidden="true"></span>
          {{ error ? 'MEDIA LINK ERROR' : 'MEDIA LINK' }}
        </span>
        <span class="module-code">MEDIA</span>
        <button class="ghost-btn" type="button" :disabled="loading" @click="refresh">
          <span aria-hidden="true">↻</span>
          {{ loading ? '读取中…' : '刷新媒体' }}
        </button>
      </div>
    </header>

    <div v-if="error" class="console-alert" role="alert">
      <strong>媒体列表读取失败</strong>
      <span>{{ error }}</span>
      <button type="button" class="ghost-btn" @click="refresh">重试</button>
    </div>

    <div v-if="toast.text" class="media-toast" :class="toast.kind" role="status">
      <span aria-hidden="true">●</span>
      {{ toast.text }}
    </div>

    <section class="console-panel media-console" aria-label="媒体库">
      <div class="media-toolbar">
        <div class="media-filters">
          <div class="media-segment" role="group" aria-label="媒体类型筛选">
            <button
              v-for="option in typeOptions"
              :key="option.value"
              type="button"
              :class="{ active: typeFilter === option.value }"
              :aria-pressed="typeFilter === option.value"
              @click="changeType(option.value)"
            >
              {{ option.label }}
            </button>
          </div>
          <label class="media-field">
            <span>设备</span>
            <select v-model="deviceFilter" aria-label="按设备筛选" @change="reload">
              <option value="">全部设备</option>
              <option v-for="device in devices" :key="device.sn" :value="device.sn">
                {{ device.name || device.sn }} · {{ device.sn }}
              </option>
            </select>
          </label>
          <label class="media-field">
            <span>每页</span>
            <select v-model.number="pageSize" aria-label="每页数量" @change="reload">
              <option :value="12">12</option>
              <option :value="24">24</option>
              <option :value="48">48</option>
            </select>
          </label>
        </div>
        <div class="media-summary">
          <span class="media-total">{{ total }} FILES</span>
          <span class="media-cursor">NEXT CURSOR {{ displayCursor }}</span>
        </div>
      </div>

      <div v-if="selectedIds.length" class="media-selection" role="region" aria-label="批量操作">
        <span>已选 <strong>{{ selectedIds.length }}</strong> 个文件</span>
        <div class="media-selection-actions">
          <button type="button" class="ghost-btn" @click="clearSelection">清除选择</button>
          <button type="button" class="danger-btn" @click="openDelete">批量删除</button>
        </div>
      </div>

      <div v-if="loading && !items.length" class="media-state" role="status">
        <span class="empty-pulse" aria-hidden="true"></span>
        正在读取媒体文件…
      </div>
      <div v-else-if="!items.length" class="media-state">
        <div class="media-empty-icon" aria-hidden="true">▣</div>
        <strong>{{ hasFilter ? '没有匹配的媒体文件' : '媒体库暂无文件' }}</strong>
        <p>
          {{
            hasFilter
              ? '调整设备或类型筛选后重试。'
              : '飞行任务产生的照片与视频上传后会出现在这里。'
          }}
        </p>
        <button v-if="hasFilter" type="button" class="ghost-btn" @click="clearFilters">
          清除筛选
        </button>
      </div>

      <div v-else class="media-grid">
        <article
          v-for="item in items"
          :key="item.fileId"
          class="media-card"
          :class="{ selected: isSelected(item) }"
        >
          <div class="media-thumb-wrap">
            <button
              type="button"
              class="media-thumb"
              :aria-label="'预览 ' + item.fileName"
              @click="openPreview(item)"
            >
              <img
                v-if="thumbUrl(item)"
                :src="thumbUrl(item)"
                alt=""
                loading="lazy"
                @error="markThumbFailed(item)"
              />
              <span v-else class="media-thumb-fallback" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none">
                  <path
                    d="M4 5.5h16v13H4zM4 15l4.2-4.2 3.4 3.4L15 10.8l5 5"
                    stroke="currentColor"
                    stroke-width="1.4"
                    stroke-linejoin="round"
                  />
                  <circle cx="9" cy="9" r="1.4" fill="currentColor" />
                </svg>
              </span>
              <span class="media-kind" :class="'kind-' + item.mediaType">
                {{ kindLabel(item.mediaType) }}
              </span>
              <span class="media-thumb-hint">预览</span>
            </button>
            <label class="media-check">
              <input
                type="checkbox"
                :aria-label="'选择 ' + item.fileName"
                :checked="isSelected(item)"
                @change="toggleSelect(item)"
              />
            </label>
          </div>

          <div class="media-meta">
            <strong class="media-name" :title="item.fileName">{{ item.fileName }}</strong>
            <p class="media-sub">
              <span>{{ item.deviceSn || '未知设备' }}</span>
              <span>{{ formatDate(item.createdAt) }}</span>
            </p>
            <p class="media-sub">
              <span>{{ formatSize(item.size) }}</span>
              <span v-if="item.width && item.height">{{ item.width }}×{{ item.height }}</span>
              <span>{{ item.suffix ? item.suffix.toUpperCase() : '—' }}</span>
            </p>
          </div>

          <div class="media-actions">
            <button type="button" class="ghost-btn small" @click="openPreview(item)">预览</button>
            <button
              type="button"
              class="ghost-btn small"
              :disabled="downloadingId === item.fileId"
              @click="download(item)"
            >
              {{ downloadingId === item.fileId ? '获取中…' : '下载' }}
            </button>
          </div>
        </article>
      </div>

      <footer v-if="items.length" class="media-pager">
        <span>已加载 {{ items.length }} / {{ total }} 个文件</span>
        <button
          v-if="hasMore"
          type="button"
          class="primary-btn"
          :disabled="loadingMore"
          @click="loadMore"
        >
          {{ loadingMore ? '加载中…' : '加载更多' }}
        </button>
        <span v-else class="media-end">已到末页</span>
      </footer>
    </section>

    <Teleport to="body">
      <div
        v-if="preview.open"
        class="media-modal"
        role="dialog"
        aria-modal="true"
        aria-label="媒体预览"
        @click.self="closePreview"
      >
        <div class="media-modal-card preview-card">
          <header class="media-modal-head">
            <div>
              <span class="module-eyebrow">MEDIA PREVIEW</span>
              <h2>{{ preview.item.fileName }}</h2>
            </div>
            <button
              ref="previewCloseRef"
              type="button"
              class="media-modal-close"
              aria-label="关闭预览"
              @click="closePreview"
            >
              ×
            </button>
          </header>

          <div class="media-preview-stage">
            <div v-if="preview.loading" class="media-state" role="status">
              <span class="empty-pulse" aria-hidden="true"></span>
              正在获取预览地址…
            </div>
            <p v-else-if="preview.error" class="media-preview-error" role="alert">
              {{ preview.error }}
            </p>
            <img
              v-else-if="preview.item.mediaType === 'image'"
              :src="preview.url"
              :alt="preview.item.fileName"
            />
            <video
              v-else-if="preview.item.mediaType === 'video'"
              :src="preview.url"
              controls
              autoplay
              playsinline
            ></video>
            <div v-else class="media-preview-error">
              该文件类型暂不支持在线预览，请下载后查看。
            </div>
          </div>

          <dl class="media-facts">
            <div>
              <dt>文件 ID</dt>
              <dd>{{ preview.item.fileId }}</dd>
            </div>
            <div>
              <dt>设备 SN</dt>
              <dd>{{ preview.item.deviceSn || '—' }}</dd>
            </div>
            <div>
              <dt>类型</dt>
              <dd>{{ kindLabel(preview.item.mediaType) }}</dd>
            </div>
            <div>
              <dt>大小</dt>
              <dd>{{ formatSize(preview.item.size) }}</dd>
            </div>
            <div>
              <dt>分辨率</dt>
              <dd>
                {{
                  preview.item.width && preview.item.height
                    ? `${preview.item.width}×${preview.item.height}`
                    : '—'
                }}
              </dd>
            </div>
            <div>
              <dt>创建时间</dt>
              <dd>{{ formatDate(preview.item.createdAt) }}</dd>
            </div>
          </dl>

          <footer class="media-modal-foot">
            <span class="media-modal-hint">下载地址由 SDK 临时生成，请及时使用。</span>
            <div class="media-modal-actions">
              <button type="button" class="ghost-btn" @click="closePreview">关闭</button>
              <button
                type="button"
                class="primary-btn"
                :disabled="downloadingId === preview.item.fileId"
                @click="download(preview.item)"
              >
                {{ downloadingId === preview.item.fileId ? '获取中…' : '下载文件' }}
              </button>
            </div>
          </footer>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div
        v-if="deleteState.open"
        class="media-modal"
        role="dialog"
        aria-modal="true"
        aria-label="确认批量删除"
        @click.self="closeDelete"
      >
        <div class="media-modal-card delete-card">
          <span class="media-danger-mark" aria-hidden="true">!</span>
          <h2>删除 {{ selectedIds.length }} 个媒体文件？</h2>
          <p>删除操作不可恢复，文件将从媒体库与对象存储中移除。</p>
          <p v-if="deleteState.error" class="media-preview-error" role="alert">
            {{ deleteState.error }}
          </p>
          <div class="media-modal-actions">
            <button type="button" class="ghost-btn" :disabled="deleteState.busy" @click="closeDelete">
              取消
            </button>
            <button type="button" class="danger-btn" :disabled="deleteState.busy" @click="confirmDelete">
              {{ deleteState.busy ? '删除中…' : '确认删除' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  deleteMediaFiles,
  fetchDevices,
  fetchMedia,
  fetchMediaDownloadUrl
} from '../api'

const typeOptions = [
  { value: 'all', label: '全部' },
  { value: 'photo', label: '图片' },
  { value: 'video', label: '视频' }
]

const items = ref([])
const devices = ref([])
const typeFilter = ref('all')
const deviceFilter = ref('')
const pageSize = ref(24)
const nextCursor = ref(-1)
const hasMore = ref(false)
const total = ref(0)
const loading = ref(false)
const loadingMore = ref(false)
const error = ref('')
const toast = reactive({ text: '', kind: 'ok' })
const selected = reactive({})
const failedThumbs = reactive({})
const downloadingId = ref(0)

const preview = reactive({
  open: false,
  item: {},
  url: '',
  loading: false,
  error: ''
})
const previewCloseRef = ref(null)

const deleteState = reactive({ open: false, busy: false, error: '' })

let loadSeq = 0
let previewSeq = 0
let toastTimer = null

const selectedIds = computed(() =>
  items.value.filter((item) => selected[item.fileId]).map((item) => item.fileId)
)
const hasFilter = computed(
  () => typeFilter.value !== 'all' || Boolean(deviceFilter.value)
)
const displayCursor = computed(() => (nextCursor.value < 0 ? 0 : nextCursor.value))

function showToast(text, kind = 'ok') {
  toast.text = text
  toast.kind = kind
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toast.text = ''
    toastTimer = null
  }, 3200)
}

async function loadDevices() {
  try {
    const list = await fetchDevices()
    devices.value = (list || []).slice().sort((left, right) => {
      const leftRank = left.deviceClass === 'drone' ? 0 : 1
      const rightRank = right.deviceClass === 'drone' ? 0 : 1
      if (leftRank !== rightRank) return leftRank - rightRank
      return (left.name || left.sn || '').localeCompare(right.name || right.sn || '')
    })
  } catch {
    // 设备筛选不可用时不阻塞媒体列表
    devices.value = []
  }
}

async function loadMedia(append = false) {
  if (append && (!hasMore.value || loadingMore.value)) return
  const sequence = ++loadSeq
  if (append) {
    loadingMore.value = true
  } else {
    loading.value = true
    error.value = ''
    items.value = []
    total.value = 0
    hasMore.value = false
    clearSelection()
  }
  try {
    const page = await fetchMedia({
      deviceSn: deviceFilter.value,
      type: typeFilter.value,
      cursor: append ? nextCursor.value : 0,
      pageSize: pageSize.value
    })
    if (sequence !== loadSeq) return
    const incoming = page.items || []
    if (append) {
      const seen = new Set(items.value.map((item) => item.fileId))
      items.value = items.value.concat(
        incoming.filter((item) => !seen.has(item.fileId))
      )
    } else {
      items.value = incoming
    }
    nextCursor.value = page.nextIndex
    hasMore.value = Boolean(page.hasMore)
    total.value = page.total || items.value.length
  } catch (requestError) {
    if (sequence === loadSeq) {
      error.value = requestError.message || '读取媒体列表失败'
    }
  } finally {
    if (sequence === loadSeq) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

function refresh() {
  loadMedia(false)
}

function reload() {
  loadMedia(false)
}

function loadMore() {
  loadMedia(true)
}

function changeType(value) {
  if (typeFilter.value === value) return
  typeFilter.value = value
  loadMedia(false)
}

function clearFilters() {
  typeFilter.value = 'all'
  deviceFilter.value = ''
  loadMedia(false)
}

function clearSelection() {
  for (const key of Object.keys(selected)) {
    delete selected[key]
  }
}

function isSelected(item) {
  return Boolean(selected[item.fileId])
}

function toggleSelect(item) {
  if (selected[item.fileId]) {
    delete selected[item.fileId]
  } else {
    selected[item.fileId] = true
  }
}

function markThumbFailed(item) {
  failedThumbs[item.fileId] = true
}

function thumbUrl(item) {
  if (failedThumbs[item.fileId]) return ''
  if (typeof item.filePath === 'string' && /^https?:\/\//i.test(item.filePath)) {
    return item.filePath
  }
  return ''
}

function kindLabel(kind) {
  if (kind === 'image') return '图片'
  if (kind === 'video') return '视频'
  return '文件'
}

function formatSize(size) {
  const bytes = Number(size)
  if (!Number.isFinite(bytes) || bytes <= 0) return '—'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let index = 0
  while (value >= 1024 && index < units.length - 1) {
    value /= 1024
    index += 1
  }
  const precision = value >= 100 || index === 0 ? 0 : 1
  return `${value.toFixed(precision)} ${units[index]}`
}

function formatDate(value) {
  if (!value) return '—'
  let date
  if (typeof value === 'number') {
    date = new Date(value < 1e12 ? value * 1000 : value)
  } else if (/^\d+$/.test(String(value))) {
    const numeric = Number(value)
    date = new Date(numeric < 1e12 ? numeric * 1000 : numeric)
  } else {
    date = new Date(value)
  }
  if (Number.isNaN(date.getTime())) return String(value)
  return date.toLocaleString('zh-CN', { hour12: false })
}

async function openPreview(item) {
  preview.open = true
  preview.item = item
  preview.url = ''
  preview.error = ''
  preview.loading = true
  const sequence = ++previewSeq
  try {
    const result = await fetchMediaDownloadUrl(item.fileId)
    if (sequence !== previewSeq) return
    preview.url = result.url
  } catch (requestError) {
    if (sequence === previewSeq) {
      preview.error = requestError.message || '获取预览地址失败'
    }
  } finally {
    if (sequence === previewSeq) {
      preview.loading = false
    }
  }
  nextTick(() => {
    if (previewCloseRef.value) previewCloseRef.value.focus()
  })
}

function closePreview() {
  previewSeq += 1
  preview.open = false
  preview.url = ''
  preview.error = ''
  preview.loading = false
}

async function download(item) {
  downloadingId.value = item.fileId
  try {
    const result = await fetchMediaDownloadUrl(item.fileId)
    if (!result || !result.url) {
      throw new Error('下载地址为空')
    }
    const link = document.createElement('a')
    link.href = result.url
    link.download = item.fileName || 'media'
    link.target = '_blank'
    link.rel = 'noopener'
    document.body.appendChild(link)
    link.click()
    link.remove()
    showToast(`已获取 ${item.fileName} 的下载地址`)
  } catch (requestError) {
    showToast(`下载失败：${requestError.message || '未知错误'}`, 'warn')
  } finally {
    downloadingId.value = 0
  }
}

function openDelete() {
  if (!selectedIds.value.length) return
  deleteState.open = true
  deleteState.error = ''
}

function closeDelete() {
  if (deleteState.busy) return
  deleteState.open = false
  deleteState.error = ''
}

async function confirmDelete() {
  const ids = [...selectedIds.value]
  if (!ids.length) return
  deleteState.busy = true
  deleteState.error = ''
  try {
    const result = await deleteMediaFiles(ids)
    deleteState.open = false
    clearSelection()
    showToast(`已删除 ${result && result.deleted ? result.deleted : ids.length} 个文件`)
    await loadMedia(false)
  } catch (requestError) {
    deleteState.error = requestError.message || '删除失败'
  } finally {
    deleteState.busy = false
  }
}

function handleKeydown(event) {
  if (event.key !== 'Escape') return
  if (deleteState.open) {
    closeDelete()
  } else if (preview.open) {
    closePreview()
  }
}

onMounted(() => {
  loadDevices()
  loadMedia(false)
  window.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  loadSeq += 1
  previewSeq += 1
  if (toastTimer) clearTimeout(toastTimer)
  window.removeEventListener('keydown', handleKeydown)
})
</script>

<style scoped>
.media-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.media-header-tools {
  display: flex;
  align-items: center;
  gap: 10px;
}

.media-console {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.media-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: rgba(8, 16, 30, 0.55);
}

.media-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.media-segment {
  display: inline-flex;
  padding: 3px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: rgba(5, 11, 22, 0.7);
}

.media-segment button {
  padding: 6px 14px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--muted);
  font-size: 11.5px;
  cursor: pointer;
  transition:
    background 0.18s ease,
    color 0.18s ease;
}

.media-segment button:hover {
  color: var(--text);
}

.media-segment button.active {
  background: rgba(74, 168, 255, 0.18);
  color: #dceeff;
  box-shadow: inset 0 0 0 1px rgba(74, 168, 255, 0.32);
}

.media-field {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--muted);
  font-size: 10.5px;
  letter-spacing: 0.04em;
}

.media-field select {
  min-width: 170px;
  padding: 7px 10px;
  border: 1px solid var(--border);
  border-radius: 8px;
  outline: none;
  background: rgba(5, 11, 22, 0.8);
  color: var(--text);
  font-size: 11.5px;
}

.media-field select:focus-visible {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px rgba(74, 168, 255, 0.14);
}

.media-summary {
  display: flex;
  align-items: center;
  gap: 12px;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9.5px;
  letter-spacing: 0.06em;
}

.media-total {
  color: var(--accent-2);
}

.media-selection {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  border: 1px solid rgba(74, 168, 255, 0.3);
  border-radius: var(--radius-sm);
  background: rgba(74, 168, 255, 0.07);
  color: var(--text-soft);
  font-size: 12px;
}

.media-selection strong {
  color: var(--accent-2);
}

.media-selection-actions {
  display: flex;
  gap: 8px;
}

.danger-btn {
  padding: 8px 14px;
  border: 1px solid rgba(255, 107, 107, 0.5);
  border-radius: 8px;
  background: rgba(255, 107, 107, 0.12);
  color: #ffb4b4;
  font-size: 11.5px;
  cursor: pointer;
  transition:
    background 0.18s ease,
    border-color 0.18s ease;
}

.danger-btn:hover:not(:disabled) {
  border-color: rgba(255, 107, 107, 0.75);
  background: rgba(255, 107, 107, 0.2);
}

.danger-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.media-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 14px;
}

.media-card {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid rgba(40, 58, 88, 0.9);
  border-radius: 12px;
  background: rgba(7, 14, 26, 0.72);
  transition:
    border-color 0.18s ease,
    transform 0.18s ease,
    box-shadow 0.18s ease;
}

.media-card:hover {
  border-color: rgba(74, 168, 255, 0.4);
  transform: translateY(-2px);
  box-shadow: 0 12px 28px rgba(0, 6, 16, 0.35);
}

.media-card.selected {
  border-color: rgba(74, 168, 255, 0.65);
  box-shadow: inset 0 0 0 1px rgba(74, 168, 255, 0.2);
}

.media-thumb-wrap {
  position: relative;
  aspect-ratio: 16 / 10;
  background:
    radial-gradient(120% 100% at 50% 0%, rgba(74, 168, 255, 0.12), transparent 65%),
    rgba(4, 9, 18, 0.9);
}

.media-thumb {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  color: rgba(138, 160, 192, 0.7);
  cursor: pointer;
}

.media-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.media-thumb-fallback svg {
  width: 46px;
  height: 46px;
}

.media-thumb-hint {
  position: absolute;
  right: 10px;
  bottom: 9px;
  padding: 3px 8px;
  border: 1px solid rgba(74, 168, 255, 0.35);
  border-radius: 999px;
  background: rgba(4, 10, 20, 0.72);
  color: #bcdfff;
  font-size: 9.5px;
  opacity: 0;
  transform: translateY(3px);
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.media-thumb:hover .media-thumb-hint,
.media-thumb:focus-visible .media-thumb-hint {
  opacity: 1;
  transform: translateY(0);
}

.media-kind {
  position: absolute;
  top: 9px;
  left: 9px;
  padding: 3px 8px;
  border: 1px solid transparent;
  border-radius: 999px;
  font-family: var(--font-mono);
  font-size: 8.5px;
  letter-spacing: 0.06em;
  backdrop-filter: blur(6px);
}

.media-kind.kind-image {
  border-color: rgba(67, 209, 122, 0.4);
  background: rgba(8, 20, 16, 0.72);
  color: #7ee2a8;
}

.media-kind.kind-video {
  border-color: rgba(74, 168, 255, 0.45);
  background: rgba(8, 15, 28, 0.72);
  color: #8fc9ff;
}

.media-kind.kind-other {
  border-color: rgba(138, 160, 192, 0.4);
  background: rgba(8, 14, 24, 0.72);
  color: var(--muted);
}

.media-check {
  position: absolute;
  top: 8px;
  right: 8px;
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  border: 1px solid rgba(138, 160, 192, 0.4);
  border-radius: 7px;
  background: rgba(4, 10, 20, 0.75);
  cursor: pointer;
}

.media-check input {
  width: 14px;
  height: 14px;
  margin: 0;
  accent-color: var(--accent);
  cursor: pointer;
}

.media-meta {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
  padding: 11px 12px 8px;
}

.media-name {
  overflow: hidden;
  color: var(--text);
  font-size: 12px;
  line-height: 1.5;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.media-sub {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.02em;
}

.media-actions {
  display: flex;
  gap: 8px;
  padding: 0 12px 12px;
}

.ghost-btn.small {
  padding: 6px 10px;
  font-size: 10.5px;
}

.media-pager {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 14px;
  border-top: 1px solid rgba(40, 58, 88, 0.7);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.04em;
}

.media-end {
  color: rgba(138, 160, 192, 0.6);
}

.media-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 260px;
  padding: 30px;
  border: 1px dashed rgba(40, 58, 88, 0.9);
  border-radius: 12px;
  color: var(--muted);
  text-align: center;
  font-size: 12px;
}

.media-state strong {
  color: var(--text-soft);
  font-size: 13.5px;
}

.media-state p {
  max-width: 380px;
  margin: 0;
  line-height: 1.7;
}

.media-empty-icon {
  display: grid;
  place-items: center;
  width: 54px;
  height: 54px;
  margin-bottom: 4px;
  border: 1px solid rgba(74, 168, 255, 0.28);
  border-radius: 14px;
  background: rgba(74, 168, 255, 0.07);
  color: var(--accent-2);
  font-size: 24px;
}

.media-toast {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border: 1px solid rgba(67, 209, 122, 0.34);
  border-radius: var(--radius-sm);
  background: rgba(67, 209, 122, 0.08);
  color: #a9ecc6;
  font-size: 12px;
}

.media-toast.warn {
  border-color: rgba(245, 178, 72, 0.4);
  background: rgba(245, 178, 72, 0.08);
  color: #f5c77a;
}

.media-modal {
  position: fixed;
  inset: 0;
  z-index: 120;
  display: grid;
  place-items: center;
  padding: 24px;
  background: rgba(2, 6, 14, 0.78);
  backdrop-filter: blur(8px);
  overflow-y: auto;
}

.media-modal-card {
  width: min(880px, calc(100vw - 32px));
  max-height: calc(100vh - 48px);
  overflow-y: auto;
  padding: 20px;
  border: 1px solid rgba(74, 168, 255, 0.26);
  border-radius: 16px;
  background: linear-gradient(180deg, rgba(13, 24, 42, 0.99), rgba(7, 13, 24, 0.99));
  box-shadow: 0 30px 80px rgba(0, 4, 12, 0.7);
}

.media-modal-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}

.media-modal-head h2 {
  margin: 4px 0 0;
  font-size: 16px;
  line-height: 1.5;
  word-break: break-word;
}

.media-modal-close {
  padding: 2px 8px 5px;
  border: 0;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.04);
  color: var(--muted);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.media-modal-close:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}

.media-preview-stage {
  display: grid;
  place-items: center;
  min-height: 320px;
  border: 1px solid rgba(40, 58, 88, 0.8);
  border-radius: 12px;
  background: rgba(3, 8, 16, 0.9);
  overflow: hidden;
}

.media-preview-stage img,
.media-preview-stage video {
  max-width: 100%;
  max-height: 62vh;
  display: block;
}

.media-preview-error {
  max-width: 520px;
  margin: 0;
  padding: 16px;
  color: #ffb4b4;
  font-size: 12px;
  line-height: 1.7;
  text-align: center;
}

.media-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px 18px;
  margin: 16px 0 0;
  padding: 14px;
  border: 1px solid rgba(40, 58, 88, 0.7);
  border-radius: 10px;
  background: rgba(5, 11, 22, 0.5);
}

.media-facts div {
  min-width: 0;
}

.media-facts dt {
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 8.5px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.media-facts dd {
  margin: 4px 0 0;
  color: var(--text-soft);
  font-size: 11.5px;
  word-break: break-all;
}

.media-modal-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 16px;
}

.media-modal-hint {
  color: var(--muted);
  font-size: 10px;
}

.media-modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.delete-card {
  width: min(460px, calc(100vw - 32px));
  text-align: center;
}

.delete-card h2 {
  margin: 12px 0 8px;
  font-size: 16px;
}

.delete-card p {
  margin: 0 0 12px;
  color: var(--text-soft);
  font-size: 12px;
  line-height: 1.7;
}

.delete-card .media-modal-actions {
  justify-content: center;
  margin-top: 16px;
}

.media-danger-mark {
  display: inline-grid;
  place-items: center;
  width: 46px;
  height: 46px;
  border: 1px solid rgba(255, 107, 107, 0.55);
  border-radius: 50%;
  background: rgba(255, 107, 107, 0.12);
  color: #ff9b9b;
  font-family: var(--font-mono);
  font-size: 22px;
  font-weight: 700;
}

@media (max-width: 640px) {
  .media-header-tools {
    flex-wrap: wrap;
  }

  .media-field select {
    min-width: 130px;
  }

  .media-grid {
    grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
    gap: 10px;
  }

  .media-actions {
    flex-direction: column;
  }

  .media-modal {
    padding: 12px;
  }

  .media-modal-card {
    width: 100%;
    padding: 14px;
  }
}
</style>
