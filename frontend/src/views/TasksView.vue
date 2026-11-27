<template>
  <section class="module-view task-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">MISSION CONTROL</span>
        <h1>任务管理</h1>
        <p>航线任务的创建、下发与执行跟踪。暂停与恢复通过飞机级控制通道下发，飞行结束后可打开飞行记录回放。</p>
      </div>
      <div class="task-header-tools">
        <span class="link-badge" :class="{ warn: Boolean(error) }">
          <span class="link-dot" aria-hidden="true"></span>
          {{ error ? 'SDK 异常' : 'MISSION LINK' }}
        </span>
        <button class="ghost-btn" type="button" :disabled="loading" @click="loadTasks()">
          <span aria-hidden="true">↻</span>
          {{ loading ? '读取中…' : '刷新任务' }}
        </button>
        <button class="primary-btn" type="button" @click="openCreate">
          <span aria-hidden="true">＋</span>
          新建任务
        </button>
      </div>
    </header>

    <div v-if="error" class="console-alert" role="alert">
      <strong>任务列表读取失败</strong>
      <span>{{ error }}</span>
      <button type="button" class="ghost-btn" @click="loadTasks()">重试</button>
    </div>

    <div v-if="toast" class="task-toast" role="status">
      <span aria-hidden="true">●</span>
      {{ toast }}
    </div>

    <section class="console-panel task-console" aria-label="任务列表">
      <div class="tactical-head">
        <div class="tactical-title">
          <span class="rail-tag">MISSION QUEUE</span>
          <h2>航线任务</h2>
        </div>
        <div class="tactical-meta">
          <span class="live-chip"><i></i>{{ total }} TASKS</span>
          <label class="size-field">
            <span>状态</span>
            <select v-model="statusFilter" @change="reloadFromFirstPage">
              <option value="">全部</option>
              <option v-for="(meta, code) in STATUS" :key="code" :value="Number(code)">
                {{ meta.label }}
              </option>
            </select>
          </label>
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
        <table class="task-table">
          <thead>
            <tr>
              <th scope="col">任务名称</th>
              <th scope="col">状态</th>
              <th scope="col">航线</th>
              <th scope="col">执行机场</th>
              <th scope="col">计划 / 执行时间</th>
              <th scope="col">进度</th>
              <th scope="col" class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading && !items.length">
              <td colspan="7" class="table-empty">
                <span class="empty-pulse" aria-hidden="true"></span>
                正在从 FlightHub SDK 读取任务列表…
              </td>
            </tr>
            <tr v-else-if="!items.length">
              <td colspan="7" class="table-empty">
                暂无任务。点击右上角「新建任务」，选择机场与航线后下发。
              </td>
            </tr>
            <tr v-for="item in items" :key="item.uuid">
              <td>
                <div class="task-name">
                  <strong>{{ item.name || '未命名任务' }}</strong>
                  <span class="mono">{{ item.uuid }}</span>
                </div>
              </td>
              <td>
                <span class="status-chip" :class="`tone-${statusMeta(item.status).tone}`">
                  <i aria-hidden="true"></i>
                  {{ statusMeta(item.status).label }}
                </span>
                <span v-if="item.status === 3" class="status-hint">已暂停，可恢复</span>
              </td>
              <td class="mono task-wayline">{{ item.waylineUuid || '—' }}</td>
              <td class="mono">{{ item.landingDockSn || item.sn || '—' }}</td>
              <td>
                <div class="time-cell">
                  <span class="mono">{{ taskTypeLabel(item.taskType) }}</span>
                  <span class="mono">{{ timeWindow(item) }}</span>
                </div>
              </td>
              <td>
                <div v-if="item.totalWaypoints > 0" class="progress-cell">
                  <div class="progress-track">
                    <span class="progress-fill" :style="{ width: progressPercent(item) + '%' }"></span>
                  </div>
                  <span class="mono">{{ item.currentWaypointIndex }}/{{ item.totalWaypoints }}</span>
                </div>
                <span v-else class="mono">—</span>
              </td>
              <td class="col-actions">
                <div class="row-actions">
                  <button type="button" class="mini-btn" @click="openDetail(item)">详情</button>
                  <button
                    v-if="item.status === 2"
                    type="button"
                    class="mini-btn"
                    :disabled="actionBusy === item.uuid"
                    @click="controlTask(item, 'pause')"
                  >
                    {{ actionBusy === item.uuid ? '下发中…' : '暂停' }}
                  </button>
                  <button
                    v-if="item.status === 3"
                    type="button"
                    class="mini-btn accent"
                    :disabled="actionBusy === item.uuid"
                    @click="controlTask(item, 'resume')"
                  >
                    {{ actionBusy === item.uuid ? '下发中…' : '恢复' }}
                  </button>
                  <button
                    v-if="canReplay(item)"
                    type="button"
                    class="mini-btn accent"
                    @click="openReplay(item)"
                  >
                    飞行记录
                  </button>
                  <button
                    v-if="canDelete(item)"
                    type="button"
                    class="mini-btn danger"
                    @click="removeTask(item)"
                  >
                    删除
                  </button>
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

    <!-- 创建任务 -->
    <div v-if="create.open" class="dialog-backdrop" role="presentation" @click.self="closeCreate">
      <div class="dialog-card task-dialog" role="dialog" aria-modal="true" aria-labelledby="task-create-title">
        <header class="dialog-head">
          <div>
            <span class="rail-tag">CREATE MISSION</span>
            <h3 id="task-create-title">新建航线任务</h3>
          </div>
          <button type="button" class="icon-btn" aria-label="关闭" @click="closeCreate">✕</button>
        </header>

        <div class="form-grid">
          <label class="field span-2">
            <span>任务名称 <em>可选，留空自动生成</em></span>
            <input v-model.trim="create.form.name" type="text" maxlength="100" placeholder="例如：变电站夜间巡检" />
          </label>

          <label class="field">
            <span>执行机场</span>
            <select v-model="create.form.sn">
              <option value="" disabled>选择机场</option>
              <option v-for="dock in docks" :key="dock.sn" :value="dock.sn">
                {{ dock.name || dock.sn }}{{ dock.online ? '' : '（离线）' }}
              </option>
            </select>
          </label>

          <label class="field">
            <span>航线</span>
            <select v-model="create.form.waylineUuid">
              <option value="" disabled>选择航线</option>
              <option v-for="wayline in waylines" :key="wayline.uuid" :value="wayline.uuid">
                {{ wayline.name || '未命名航线' }}
              </option>
            </select>
          </label>

          <div class="field span-2">
            <span>任务类型</span>
            <div class="radio-row">
              <label class="radio-pill" :class="{ active: create.form.taskType === 1 }">
                <input v-model.number="create.form.taskType" type="radio" :value="1" />
                立即执行
              </label>
              <label class="radio-pill" :class="{ active: create.form.taskType === 2 }">
                <input v-model.number="create.form.taskType" type="radio" :value="2" />
                按时间窗执行一次
              </label>
            </div>
          </div>

          <template v-if="create.form.taskType === 2">
            <label class="field">
              <span>开始时间</span>
              <input v-model="create.form.beginAt" type="datetime-local" />
            </label>
            <label class="field">
              <span>结束时间</span>
              <input v-model="create.form.endAt" type="datetime-local" />
            </label>
          </template>

          <details class="adv span-2">
            <summary>高级参数</summary>
            <div class="adv-grid">
              <label class="field">
                <span>返航高度（米）</span>
                <input v-model.number="create.form.rthAltitude" type="number" min="1" max="1500" step="1" />
              </label>
              <label class="field">
                <span>最低返航电量（%）</span>
                <input v-model.number="create.form.minBatteryCapacity" type="number" min="0" max="100" step="1" />
              </label>
              <label class="field">
                <span>失控行为</span>
                <select v-model.number="create.form.outOfControlActionInFlight">
                  <option :value="0">悬停</option>
                  <option :value="1">返航</option>
                  <option :value="2">降落</option>
                </select>
              </label>
              <label class="field">
                <span>返航高度模式</span>
                <select v-model.number="create.form.rthMode">
                  <option :value="0">智能高度</option>
                  <option :value="1">设定高度</option>
                </select>
              </label>
              <label class="check-row span-2">
                <input v-model="create.form.breakPointResume" type="checkbox" />
                <span>启用断点续飞</span>
              </label>
            </div>
          </details>
        </div>

        <div v-if="create.codes.length" class="validity-list" role="alert">
          <strong>航线校验提示</strong>
          <span v-for="code in create.codes" :key="code" class="mono">CODE {{ code }}</span>
        </div>

        <p v-if="create.error" class="dialog-error">{{ create.error }}</p>

        <footer class="dialog-actions">
          <button type="button" class="ghost-btn" :disabled="create.busy" @click="closeCreate">取消</button>
          <button type="button" class="primary-btn" :disabled="create.busy" @click="submitCreate">
            {{ create.busy ? '下发中…' : '创建并下发' }}
          </button>
        </footer>
      </div>
    </div>

    <!-- 详情抽屉 -->
    <div v-if="detail.open" class="drawer-backdrop" role="presentation" @click.self="closeDetail">
      <aside class="task-drawer" role="dialog" aria-modal="true" aria-label="任务详情">
        <header class="drawer-head">
          <div>
            <span class="rail-tag">MISSION DETAIL</span>
            <h3>{{ detail.data ? detail.data.name || '未命名任务' : '任务详情' }}</h3>
            <p class="mono">{{ detail.uuid }}</p>
          </div>
          <button type="button" class="icon-btn" aria-label="关闭" @click="closeDetail">✕</button>
        </header>

        <div v-if="detail.busy" class="drawer-loading">
          <span class="empty-pulse" aria-hidden="true"></span>
          正在读取任务详情…
        </div>
        <p v-else-if="detail.error" class="dialog-error">{{ detail.error }}</p>

        <div v-else-if="detail.data" class="drawer-body">
          <div class="detail-status-row">
            <span class="status-chip" :class="`tone-${statusMeta(detail.data.status).tone}`">
              <i aria-hidden="true"></i>
              {{ statusMeta(detail.data.status).label }}
            </span>
            <span class="mono">{{ taskTypeLabel(detail.data.taskType) }}</span>
          </div>

          <div v-if="detail.data.totalWaypoints > 0" class="detail-progress">
            <div class="progress-track">
              <span class="progress-fill" :style="{ width: progressPercent(detail.data) + '%' }"></span>
            </div>
            <span class="mono">
              航点 {{ detail.data.currentWaypointIndex }} / {{ detail.data.totalWaypoints }} ·
              航线时长 {{ formatDuration(detail.data.waylineDuration) }}
            </span>
          </div>

          <dl class="detail-grid">
            <div><dt>任务 UUID</dt><dd class="mono">{{ detail.data.uuid }}</dd></div>
            <div><dt>机场 SN</dt><dd class="mono">{{ detail.data.landingDockSn || detail.data.sn || '—' }}</dd></div>
            <div><dt>航线 UUID</dt><dd class="mono">{{ detail.data.waylineUuid || '—' }}</dd></div>
            <div><dt>时区</dt><dd class="mono">{{ detail.data.timeZone || '—' }}</dd></div>
            <div><dt>创建时间</dt><dd class="mono">{{ formatTime(detail.data.createdAt) }}</dd></div>
            <div><dt>更新时间</dt><dd class="mono">{{ formatTime(detail.data.updatedAt) }}</dd></div>
            <div><dt>计划开始</dt><dd class="mono">{{ formatTime(detail.data.beginAt) }}</dd></div>
            <div><dt>计划结束</dt><dd class="mono">{{ formatTime(detail.data.endAt) }}</dd></div>
            <div><dt>实际起飞</dt><dd class="mono">{{ formatTime(detail.data.runAt) }}</dd></div>
            <div><dt>完成时间</dt><dd class="mono">{{ formatTime(detail.data.completedAt) }}</dd></div>
            <div><dt>返航高度</dt><dd class="mono">{{ detail.data.rthAltitude }} m</dd></div>
            <div><dt>最低电量</dt><dd class="mono">{{ detail.data.minBatteryCapacity }}%</dd></div>
            <div><dt>断点续飞</dt><dd class="mono">{{ detail.data.breakPointResume ? '已启用' : '未启用' }}</dd></div>
            <div><dt>媒体上传</dt><dd class="mono">{{ uploadStatusLabel(detail.data.mediaUploadStatus) }}</dd></div>
          </dl>

          <div v-if="detail.data.tags && detail.data.tags.length" class="tag-row">
            <span v-for="tag in detail.data.tags" :key="tag" class="type-chip">{{ tag }}</span>
          </div>
        </div>

        <footer class="drawer-actions">
          <button
            v-if="detail.data && detail.data.status === 2"
            type="button"
            class="ghost-btn"
            :disabled="actionBusy === detail.uuid"
            @click="controlTask(detail.data, 'pause', true)"
          >
            暂停任务
          </button>
          <button
            v-if="detail.data && detail.data.status === 3"
            type="button"
            class="ghost-btn"
            :disabled="actionBusy === detail.uuid"
            @click="controlTask(detail.data, 'resume', true)"
          >
            恢复任务
          </button>
          <button
            v-if="detail.data && canReplay(detail.data)"
            type="button"
            class="primary-btn"
            @click="openReplay(detail.data)"
          >
            查看飞行记录
          </button>
          <button type="button" class="ghost-btn" @click="closeDetail">关闭</button>
        </footer>
      </aside>
    </div>

    <!-- 飞行记录回放 -->
    <div v-if="replay.open" class="replay-overlay" role="dialog" aria-modal="true" aria-label="飞行记录回放">
      <iframe
        :key="replay.key"
        :src="replay.src"
        class="replay-frame"
        title="FlyDataReplay 飞行记录回放"
        allow="fullscreen; clipboard-write"
      ></iframe>
      <button type="button" class="replay-close" aria-label="关闭回放" @click="closeReplay">✕</button>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  createTask,
  deleteTask,
  fetchDevices,
  fetchTaskDetail,
  fetchTasks,
  fetchWaylines,
  pauseTask,
  resumeTask
} from '../api'

const STATUS = {
  0: { label: '待开始', tone: 'wait' },
  1: { label: '启动失败', tone: 'fail' },
  2: { label: '执行中', tone: 'run' },
  3: { label: '已暂停', tone: 'hold' },
  4: { label: '已终止', tone: 'off' },
  5: { label: '成功', tone: 'ok' },
  6: { label: '挂起', tone: 'hold' },
  7: { label: '超时', tone: 'fail' },
  8: { label: '部分执行', tone: 'hold' },
  9: { label: '准备中', tone: 'wait' },
  10: { label: '起飞排队中', tone: 'wait' }
}

const REPLAYABLE = new Set([4, 5, 7, 8])
const DELETABLE = new Set([0, 1, 4, 5, 6, 7, 8])
const CONTROL_TIMEOUT = 30000

const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const statusFilter = ref('')
const loading = ref(false)
const error = ref('')
const toast = ref('')
const actionBusy = ref('')

const devices = ref([])
const waylines = ref([])

let toastTimer = null
let pollTimer = null

const docks = computed(() =>
  devices.value.filter((device) => device.deviceClass !== 'drone')
)

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value) || 1))

const create = reactive({
  open: false,
  busy: false,
  error: '',
  codes: [],
  form: defaultForm()
})

const detail = reactive({
  open: false,
  busy: false,
  error: '',
  uuid: '',
  data: null
})

const replay = reactive({
  open: false,
  src: '',
  key: 0
})

function defaultForm() {
  const begin = new Date(Date.now() + 10 * 60 * 1000)
  begin.setSeconds(0, 0)
  const end = new Date(begin.getTime() + 60 * 60 * 1000)
  return {
    name: '',
    sn: '',
    waylineUuid: '',
    taskType: 1,
    beginAt: toLocalInput(begin),
    endAt: toLocalInput(end),
    rthAltitude: 100,
    minBatteryCapacity: 20,
    outOfControlActionInFlight: 1,
    rthMode: 0,
    breakPointResume: true
  }
}

function toLocalInput(date) {
  const pad = (value) => String(value).padStart(2, '0')
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}`
  )
}

function statusMeta(status) {
  return STATUS[status] || { label: `状态 ${status}`, tone: 'wait' }
}

function taskTypeLabel(taskType) {
  if (taskType === 1) return '立即执行'
  if (taskType === 2) return '按时间窗执行一次'
  return `类型 ${taskType}`
}

function formatTime(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  return date.toLocaleString('zh-CN', { hour12: false })
}

function timeWindow(item) {
  if (item.taskType === 2 && (item.beginAt || item.endAt)) {
    return `${formatTime(item.beginAt)} → ${formatTime(item.endAt)}`
  }
  if (item.runAt) return `起飞 ${formatTime(item.runAt)}`
  if (item.completedAt) return `完成 ${formatTime(item.completedAt)}`
  return `创建 ${formatTime(item.createdAt)}`
}

function progressPercent(item) {
  if (!item || !item.totalWaypoints) return 0
  const value = (item.currentWaypointIndex / item.totalWaypoints) * 100
  return Math.max(0, Math.min(100, Math.round(value)))
}

function formatDuration(seconds) {
  if (!seconds || seconds <= 0) return '—'
  const minutes = Math.floor(seconds / 60)
  const rest = Math.round(seconds % 60)
  return `${minutes} 分 ${rest} 秒`
}

function uploadStatusLabel(status) {
  const map = {
    0: '未上传',
    1: '上传中',
    2: '上传成功',
    3: '上传失败'
  }
  return map[status] || `状态 ${status}`
}

function canReplay(item) {
  return Boolean(item) && (REPLAYABLE.has(item.status) || Boolean(item.completedAt))
}

function canDelete(item) {
  return Boolean(item) && DELETABLE.has(item.status)
}

function showToast(message) {
  toast.value = message
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toast.value = ''
    toastTimer = null
  }, 4200)
}

async function loadTasks(silent = false) {
  if (!silent) loading.value = true
  error.value = ''
  try {
    const result = await fetchTasks(
      page.value,
      pageSize.value,
      statusFilter.value === '' ? null : statusFilter.value
    )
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
    if (!silent) loading.value = false
  }
}

function gotoPage(nextPage) {
  const target = Math.min(Math.max(1, nextPage), totalPages.value)
  if (target === page.value) return
  page.value = target
  loadTasks()
}

function reloadFromFirstPage() {
  page.value = 1
  loadTasks()
}

async function loadReferenceData() {
  try {
    const [deviceResult, waylineResult] = await Promise.all([
      fetchDevices(),
      fetchWaylines(1, 100)
    ])
    devices.value = Array.isArray(deviceResult) ? deviceResult : []
    waylines.value = Array.isArray(waylineResult.items) ? waylineResult.items : []
  } catch (requestError) {
    // 仅影响创建表单，不阻塞任务列表
    console.warn('任务表单参考数据加载失败', requestError)
  }
}

async function openCreate() {
  create.open = true
  create.busy = false
  create.error = ''
  create.codes = []
  create.form = defaultForm()
  if (!docks.value.length || !waylines.value.length) {
    await loadReferenceData()
  }
}

function closeCreate() {
  if (create.busy) return
  create.open = false
}

async function submitCreate() {
  if (create.busy) return
  const form = create.form
  if (!form.sn) {
    create.error = '请选择执行任务的机场'
    return
  }
  if (!form.waylineUuid) {
    create.error = '请选择航线'
    return
  }

  const payload = {
    name: form.name || null,
    sn: form.sn,
    waylineUuid: form.waylineUuid,
    taskType: form.taskType,
    rthAltitude: Number(form.rthAltitude) || 100,
    rthMode: Number(form.rthMode) || 0,
    minBatteryCapacity:
      form.minBatteryCapacity === '' ? 20 : Number(form.minBatteryCapacity),
    outOfControlActionInFlight: Number(form.outOfControlActionInFlight),
    breakPointResume: Boolean(form.breakPointResume)
  }

  if (form.taskType === 2) {
    const begin = form.beginAt ? new Date(form.beginAt).getTime() : NaN
    const end = form.endAt ? new Date(form.endAt).getTime() : NaN
    if (Number.isNaN(begin) || Number.isNaN(end)) {
      create.error = '请填写完整的开始与结束时间'
      return
    }
    if (begin >= end) {
      create.error = '开始时间必须早于结束时间'
      return
    }
    payload.beginAt = begin
    payload.endAt = end
  }

  create.busy = true
  create.error = ''
  create.codes = []
  try {
    const result = await createTask(payload)
    create.codes = Array.isArray(result.waylineValidityCheckCodes)
      ? result.waylineValidityCheckCodes
      : []
    showToast(
      payload.taskType === 1
        ? '任务已创建并下发，正在执行'
        : '任务已创建，将在时间窗内执行'
    )
    create.open = false
    await loadTasks()
  } catch (requestError) {
    create.error = requestError.message
  } finally {
    create.busy = false
  }
}

async function openDetail(item) {
  detail.open = true
  detail.uuid = item.uuid
  detail.busy = true
  detail.error = ''
  detail.data = item
  try {
    detail.data = await fetchTaskDetail(item.uuid)
  } catch (requestError) {
    detail.error = requestError.message
  } finally {
    detail.busy = false
  }
}

function closeDetail() {
  detail.open = false
  detail.data = null
  detail.error = ''
}

async function controlTask(item, action, fromDrawer = false) {
  if (!item || actionBusy.value) return
  actionBusy.value = item.uuid
  const label = action === 'pause' ? '暂停' : '恢复'
  try {
    const request =
      action === 'pause' ? pauseTask : resumeTask
    await withTimeout(request(item.uuid), CONTROL_TIMEOUT, `${label}指令超时`)
    showToast(`任务已${label}`)
    await loadTasks(true)
    if (fromDrawer && detail.open) {
      const fresh = await fetchTaskDetail(item.uuid)
      detail.data = fresh
    }
  } catch (requestError) {
    const message = `任务${label}失败：${requestError.message}`
    if (fromDrawer) {
      detail.error = message
    } else {
      error.value = message
    }
  } finally {
    actionBusy.value = ''
  }
}

function withTimeout(promise, timeout, message) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(message)), timeout)
    promise.then(
      (value) => {
        clearTimeout(timer)
        resolve(value)
      },
      (reason) => {
        clearTimeout(timer)
        reject(reason)
      }
    )
  })
}

async function removeTask(item) {
  const label = item.name || item.uuid
  if (!window.confirm(`确定删除任务「${label}」吗？该操作不可撤销。`)) {
    return
  }
  try {
    await deleteTask(item.uuid)
    showToast('任务已删除')
    await loadTasks()
  } catch (requestError) {
    error.value = `删除任务失败：${requestError.message}`
  }
}

function openReplay(item) {
  const params = new URLSearchParams({ taskId: item.uuid })
  if (item.name) params.set('name', item.name)
  replay.src = `/fly-data.html?${params.toString()}`
  replay.key += 1
  replay.open = true
}

function closeReplay() {
  replay.open = false
  replay.src = ''
}

function handleMessage(event) {
  if (event.origin !== window.location.origin) return
  const data = event.data
  if (!data || data.source !== 'skyfalcon-flydata') return
  if (data.type === 'ready') {
    showToast('飞行记录已加载')
  } else if (data.type === 'error') {
    showToast(`回放加载失败：${data.message || '未知错误'}`)
  } else if (data.type === 'back' || data.type === 'closed') {
    closeReplay()
  }
}

onMounted(() => {
  window.addEventListener('message', handleMessage)
  loadTasks()
  loadReferenceData()
  pollTimer = setInterval(() => {
    if (document.visibilityState === 'visible' && !detail.open && !replay.open) {
      loadTasks(true)
    }
  }, 7000)
})

onBeforeUnmount(() => {
  window.removeEventListener('message', handleMessage)
  if (toastTimer) clearTimeout(toastTimer)
  if (pollTimer) clearInterval(pollTimer)
})
</script>

<style scoped>
.task-header-tools {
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

.icon-btn {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: transparent;
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}

.icon-btn:hover {
  color: var(--text);
  border-color: var(--border-strong);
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

.task-toast {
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
  flex-wrap: wrap;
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

.task-console {
  min-height: 420px;
}

.table-wrap {
  flex: 1;
  overflow: auto;
}

.task-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.task-table thead th {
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

.task-table tbody td {
  padding: 11px 14px;
  border-bottom: 1px solid rgba(30, 44, 70, 0.55);
  color: var(--text-soft);
  vertical-align: middle;
}

.task-table tbody tr:hover {
  background: rgba(74, 168, 255, 0.05);
}

.mono {
  font-family: var(--font-mono);
  font-size: 10.5px;
  color: var(--muted);
}

.task-name {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 170px;
}

.task-name strong {
  color: var(--text);
  font-size: 12.5px;
  font-weight: 600;
}

.task-name span {
  font-size: 9.5px;
  letter-spacing: 0.02em;
}

.task-wayline {
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.time-cell {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.status-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 9px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: rgba(13, 23, 40, 0.7);
  color: var(--text-soft);
  font-size: 10px;
  white-space: nowrap;
}

.status-chip i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 7px currentColor;
}

.status-chip.tone-run {
  border-color: rgba(46, 230, 214, 0.4);
  background: rgba(46, 230, 214, 0.1);
  color: var(--accent-2);
}

.status-chip.tone-ok {
  border-color: rgba(60, 220, 130, 0.4);
  background: rgba(60, 220, 130, 0.1);
  color: #5ce6a0;
}

.status-chip.tone-fail {
  border-color: rgba(255, 90, 90, 0.42);
  background: rgba(255, 90, 90, 0.1);
  color: #ff9a9a;
}

.status-chip.tone-hold,
.status-chip.tone-warn {
  border-color: rgba(245, 185, 66, 0.42);
  background: rgba(245, 185, 66, 0.1);
  color: var(--warn);
}

.status-chip.tone-wait {
  border-color: rgba(74, 168, 255, 0.34);
  background: rgba(74, 168, 255, 0.08);
  color: var(--accent);
}

.status-chip.tone-off {
  color: var(--muted);
}

.status-hint {
  display: block;
  margin-top: 4px;
  font-size: 9.5px;
  color: var(--muted);
}

.progress-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 110px;
}

.progress-track {
  width: 100%;
  height: 4px;
  border-radius: 999px;
  background: rgba(30, 44, 70, 0.9);
  overflow: hidden;
}

.progress-fill {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--accent), var(--accent-2));
  box-shadow: 0 0 10px rgba(46, 230, 214, 0.4);
  transition: width 0.4s ease;
}

.col-actions {
  text-align: right;
}

.row-actions {
  display: inline-flex;
  flex-wrap: wrap;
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

.mini-btn:hover:not(:disabled) {
  border-color: var(--accent);
  color: var(--text);
}

.mini-btn.accent {
  border-color: rgba(46, 230, 214, 0.4);
  color: var(--accent-2);
}

.mini-btn.accent:hover:not(:disabled) {
  border-color: var(--accent-2);
}

.mini-btn.danger:hover:not(:disabled) {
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
  animation: task-pulse 1.6s ease-in-out infinite;
}

@keyframes task-pulse {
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

/* ── 弹窗 ─────────────────────────────────────────────── */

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
  width: min(680px, 100%);
  max-height: calc(100vh - 60px);
  overflow-y: auto;
  padding: 22px;
  border: 1px solid var(--border-strong);
  border-radius: 14px;
  background: linear-gradient(180deg, #0b1526, #060b16);
  box-shadow: var(--shadow);
}

.dialog-head,
.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
}

.dialog-head h3,
.drawer-head h3 {
  margin: 4px 0 0;
  font-size: 17px;
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
  margin-top: 18px;
}

.span-2 {
  grid-column: span 2;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 11px;
  color: var(--muted);
}

.field > span em {
  font-style: normal;
  color: rgba(138, 160, 192, 0.7);
  font-size: 10px;
  margin-left: 4px;
}

.field input,
.field select {
  padding: 9px 11px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: rgba(9, 17, 31, 0.92);
  color: var(--text);
  font-size: 13px;
  outline: none;
  font-family: inherit;
}

.field input:focus-visible,
.field select:focus-visible {
  border-color: var(--accent);
}

.radio-row {
  display: flex;
  gap: 10px;
}

.radio-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 13px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: rgba(9, 17, 31, 0.7);
  color: var(--text-soft);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.radio-pill input {
  accent-color: var(--accent);
}

.radio-pill.active {
  border-color: rgba(74, 168, 255, 0.6);
  background: rgba(74, 168, 255, 0.12);
  color: #d9ecff;
}

.adv {
  border: 1px solid rgba(40, 58, 88, 0.7);
  border-radius: 10px;
  background: rgba(9, 17, 31, 0.5);
  padding: 10px 14px;
}

.adv summary {
  cursor: pointer;
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  color: var(--accent-2);
}

.adv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 12px;
}

.check-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--text-soft);
}

.check-row input {
  accent-color: var(--accent);
}

.validity-list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
  padding: 9px 12px;
  border: 1px solid rgba(245, 185, 66, 0.36);
  border-radius: 8px;
  background: rgba(245, 185, 66, 0.08);
  color: var(--warn);
  font-size: 11px;
}

.validity-list strong {
  font-size: 11px;
}

.dialog-error {
  margin: 12px 0 0;
  color: #ff9a9a;
  font-size: 11px;
}

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 18px;
}

/* ── 详情抽屉 ─────────────────────────────────────────── */

.drawer-backdrop {
  position: fixed;
  inset: 0;
  z-index: 65;
  display: flex;
  justify-content: flex-end;
  background: rgba(3, 7, 14, 0.66);
  backdrop-filter: blur(3px);
}

.task-drawer {
  width: min(520px, 100%);
  height: 100%;
  display: flex;
  flex-direction: column;
  border-left: 1px solid var(--border-strong);
  background: linear-gradient(180deg, #0a1424, #060b16 60%);
  box-shadow: -24px 0 60px rgba(0, 0, 0, 0.5);
}

.drawer-head {
  padding: 20px 22px 16px;
  border-bottom: 1px solid rgba(40, 58, 88, 0.7);
}

.drawer-head .mono {
  margin: 6px 0 0;
  font-size: 9.5px;
  word-break: break-all;
}

.drawer-loading {
  padding: 42px 22px;
  color: var(--muted);
  font-size: 12px;
}

.drawer-body {
  flex: 1;
  overflow-y: auto;
  padding: 18px 22px;
}

.detail-status-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.detail-progress {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 12px;
  margin-bottom: 16px;
  border: 1px solid rgba(46, 230, 214, 0.2);
  border-radius: 10px;
  background: rgba(46, 230, 214, 0.05);
}

.detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
  margin: 0;
}

.detail-grid > div {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.detail-grid dt {
  font-size: 10px;
  color: var(--muted);
  letter-spacing: 0.04em;
}

.detail-grid dd {
  margin: 0;
  font-size: 11.5px;
  color: var(--text-soft);
  word-break: break-all;
}

.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 18px;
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

.drawer-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 10px;
  padding: 14px 22px;
  border-top: 1px solid rgba(40, 58, 88, 0.7);
  background: rgba(6, 11, 22, 0.7);
}

/* ── 回放 ─────────────────────────────────────────────── */

.replay-overlay {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: #060b16;
}

.replay-frame {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
}

.replay-close {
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

.replay-close:hover {
  color: #fff;
  border-color: var(--accent);
}

@media (max-width: 900px) {
  .task-table {
    min-width: 980px;
  }

  .table-wrap {
    overflow-x: auto;
  }

  .form-grid,
  .adv-grid,
  .detail-grid {
    grid-template-columns: 1fr;
  }

  .span-2 {
    grid-column: span 1;
  }
}
</style>
