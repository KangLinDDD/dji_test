<template>
  <section class="module-view device-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">FLEET TELEMETRY</span>
        <h1>设备管理</h1>
        <p>机场、飞机与负载的统一台账。拓扑、详情与 OSD 遥测均来自 FlightHub SDK 实时推送。</p>
      </div>
      <div class="device-header-tools">
        <span class="link-badge" :class="linkState.className">
          <span class="link-dot" aria-hidden="true"></span>
          {{ linkState.label }}
        </span>
        <button class="ghost-btn" type="button" :disabled="loading.tree" @click="refreshAll">
          <span aria-hidden="true">↻</span>
          {{ loading.tree ? '刷新中…' : '刷新台账' }}
        </button>
        <span class="module-code">FLEET</span>
      </div>
    </header>

    <div v-if="treeError" class="console-alert" role="alert">
      <strong>设备拓扑加载失败</strong>
      <span>{{ treeError }}</span>
      <button type="button" class="ghost-btn" @click="refreshAll">重试</button>
    </div>

    <div class="device-console">
      <!-- 左：拓扑树 -->
      <section class="rail-panel device-tree-panel" aria-label="设备拓扑树">
        <div class="rail-head">
          <div class="rail-head-copy">
            <span class="rail-tag">TOPOLOGY</span>
            <h2 class="rail-title">设备拓扑</h2>
          </div>
          <span class="rail-index">{{ deviceRows.length }} DEV</span>
        </div>

        <div class="tree-toolbar">
          <div class="tree-search">
            <span aria-hidden="true">⌕</span>
            <input
              v-model.trim="keyword"
              type="search"
              placeholder="搜索名称或 SN"
              aria-label="搜索设备"
            />
          </div>
          <button class="icon-btn" type="button" title="展开全部" @click="expandAll">⊞</button>
          <button class="icon-btn" type="button" title="收起全部" @click="collapseAll">⊟</button>
        </div>

        <div class="tree-body">
          <div v-if="!deviceRows.length && !treeError" class="empty-hint">
            <span class="empty-pulse" aria-hidden="true"></span>
            {{ loading.tree ? '正在读取工作空间设备…' : '工作空间内暂无机场或飞机' }}
          </div>

          <button
            v-for="row in visibleRows"
            :key="row.sn"
            type="button"
            class="tree-node"
            :class="{
              'is-active': row.sn === selectedSn,
              'is-offline': !row.online,
              'is-child': row.depth > 0
            }"
            :style="{ '--depth': row.depth }"
            :aria-pressed="row.sn === selectedSn"
            @click="selectDevice(row.sn)"
          >
            <span
              v-if="row.hasChildren"
              class="tree-toggle"
              role="button"
              tabindex="0"
              :aria-label="expanded.has(row.sn) ? '收起子设备' : '展开子设备'"
              @click.stop="toggleExpand(row.sn)"
              @keydown.enter.stop.prevent="toggleExpand(row.sn)"
              @keydown.space.stop.prevent="toggleExpand(row.sn)"
            >
              {{ expanded.has(row.sn) ? '−' : '+' }}
            </span>
            <span v-else class="tree-toggle is-leaf" aria-hidden="true"></span>

            <span class="tree-glyph" :class="`is-${row.classKind}`" aria-hidden="true">
              <svg v-if="row.classKind === 'dock'" viewBox="0 0 24 24" fill="none">
                <path d="M4 17h16M6 17V9l6-4 6 4v8" stroke="currentColor" stroke-width="1.6" />
                <path d="M9 17v-4h6v4" stroke="currentColor" stroke-width="1.6" />
              </svg>
              <svg v-else viewBox="0 0 24 24" fill="none">
                <circle cx="6" cy="6" r="2.4" stroke="currentColor" stroke-width="1.6" />
                <circle cx="18" cy="6" r="2.4" stroke="currentColor" stroke-width="1.6" />
                <circle cx="6" cy="18" r="2.4" stroke="currentColor" stroke-width="1.6" />
                <circle cx="18" cy="18" r="2.4" stroke="currentColor" stroke-width="1.6" />
                <path d="M8.2 7.4 15.8 16.6M15.8 7.4 8.2 16.6" stroke="currentColor" stroke-width="1.2" />
              </svg>
            </span>

            <span class="tree-copy">
              <span class="tree-name">{{ row.name }}</span>
              <span class="tree-sn">{{ row.sn }}</span>
            </span>

            <span class="tree-state" :class="{ 'is-online': row.online }">
              {{ row.online ? '在线' : '离线' }}
            </span>
          </button>
        </div>

        <footer class="tree-foot">
          <span>SDK {{ sdkStatusLabel }}</span>
          <span>{{ dockCount }} 机场 · {{ droneCount }} 飞机</span>
        </footer>
      </section>

      <!-- 中：详情 + OSD -->
      <section class="device-main">
        <div v-if="!selectedSn" class="console-panel empty-panel">
          <div class="empty-hint">
            <span class="empty-pulse" aria-hidden="true"></span>
            从左侧拓扑树选择一个设备查看详情与 OSD 遥测
          </div>
        </div>

        <template v-else>
          <article class="console-panel detail-panel" aria-label="设备详情">
            <header class="detail-head">
              <div class="detail-title">
                <span class="detail-eyebrow">DEVICE DETAIL</span>
                <h2>{{ detail?.name || selectedRow?.name || selectedSn }}</h2>
                <div class="detail-meta">
                  <span class="status-led" :class="isSelectedOnline ? 'is-online' : 'is-offline'">
                    {{ isSelectedOnline ? 'ONLINE' : 'OFFLINE' }}
                  </span>
                  <span>{{ classLabel(detail?.deviceClass || selectedRow?.deviceClass) }}</span>
                  <span>{{ detail?.modelName || detail?.modelKey || selectedRow?.modelKey || '未知机型' }}</span>
                </div>
              </div>
              <button class="ghost-btn" type="button" :disabled="loading.detail" @click="loadDetail(selectedSn)">
                {{ loading.detail ? '读取中…' : '刷新详情' }}
              </button>
            </header>

            <p v-if="detailError" class="inline-error" role="alert">{{ detailError }}</p>

            <dl class="detail-grid">
              <div>
                <dt>设备 SN</dt>
                <dd class="mono">
                  {{ detail?.sn || selectedSn }}
                  <button class="copy-btn" type="button" @click="copySn(detail?.sn || selectedSn)">
                    {{ copied ? '已复制' : '复制' }}
                  </button>
                </dd>
              </div>
              <div>
                <dt>设备类型</dt>
                <dd>{{ classLabel(detail?.deviceClass || selectedRow?.deviceClass) }}</dd>
              </div>
              <div>
                <dt>上级设备</dt>
                <dd class="mono">{{ detail?.parentSn || selectedRow?.parentSn || '—' }}</dd>
              </div>
              <div>
                <dt>固件版本</dt>
                <dd class="mono">{{ detail?.firmwareVersion || '—' }}</dd>
              </div>
              <div>
                <dt>工作状态码</dt>
                <dd class="mono">{{ detail?.workingStatus ?? '—' }}</dd>
              </div>
              <div>
                <dt>固件状态码</dt>
                <dd class="mono">{{ detail?.firmwareStatus ?? '—' }}</dd>
              </div>
              <div>
                <dt>经纬度</dt>
                <dd class="mono">{{ formatCoord(detail?.latitude, detail?.longitude) }}</dd>
              </div>
              <div>
                <dt>高度</dt>
                <dd class="mono">{{ detail?.height == null ? '—' : `${round(detail.height, 2)} m` }}</dd>
              </div>
              <div>
                <dt>位置更新</dt>
                <dd>{{ timeAgo(detail?.locatedAt) }}</dd>
              </div>
              <div>
                <dt>整机 SN</dt>
                <dd class="mono">{{ detail?.completeMachineSn || '—' }}</dd>
              </div>
            </dl>

            <div v-if="detail?.subDevices?.length" class="subdevice-block">
              <h3>子设备</h3>
              <div class="subdevice-list">
                <div v-for="sub in detail.subDevices" :key="sub.sn" class="subdevice-row">
                  <span class="status-led" :class="sub.online ? 'is-online' : 'is-offline'"></span>
                  <span class="sub-name">{{ sub.nickname || sub.sn }}</span>
                  <span class="mono">{{ sub.modelName || sub.modelKey || '—' }}</span>
                  <span class="mono">{{ sub.firmwareVersion || '—' }}</span>
                </div>
              </div>
            </div>
          </article>

          <article class="console-panel osd-panel" aria-label="OSD 遥测字段">
            <header class="panel-line">
              <div>
                <span class="detail-eyebrow">OSD SNAPSHOT</span>
                <h2>遥测字段</h2>
              </div>
              <div class="osd-summary">
                <span>{{ osd?.fields?.length || 0 }} 字段</span>
                <span>{{ osd?.changeCount || 0 }} 次变更</span>
                <span>更新 {{ timeAgo(osd?.updatedAt) }}</span>
              </div>
            </header>

            <div v-if="!osd?.fields?.length" class="empty-hint compact">
              <span class="empty-pulse" aria-hidden="true"></span>
              等待设备上报 OSD 数据…
            </div>

            <div v-else class="osd-grid">
              <div v-for="field in osdFields" :key="field.key" class="osd-field">
                <span class="osd-label">{{ field.label }}</span>
                <span class="osd-value">
                  {{ field.value }}<em v-if="field.unit">{{ field.unit }}</em>
                </span>
                <span class="osd-foot">
                  <span class="osd-source">{{ field.source }}</span>
                  <span>{{ timeAgo(field.updatedAt) }}</span>
                </span>
              </div>
            </div>
          </article>
        </template>
      </section>

      <!-- 右：变更记录 + 状态快照 -->
      <section class="rail-panel device-log-panel" aria-label="OSD 变更记录">
        <div class="rail-head">
          <div class="rail-head-copy">
            <span class="rail-tag">CHANGE LOG</span>
            <h2 class="rail-title">OSD 变更记录</h2>
          </div>
          <span class="rail-index">{{ changes.length }}</span>
        </div>

        <div class="log-body">
          <div v-if="!changes.length" class="empty-hint compact">
            <span class="empty-pulse" aria-hidden="true"></span>
            暂无变更记录
          </div>
          <ol v-else class="log-list">
            <li v-for="change in changes" :key="change.seq" class="log-row">
              <time class="log-time">{{ clockTime(change.at) }}</time>
              <div class="log-main">
                <span class="log-label">{{ change.label }}</span>
                <span class="log-value">
                  <span v-if="change.previous" class="log-prev">{{ change.previous }} →</span>
                  {{ change.value }}<em v-if="change.unit">{{ change.unit }}</em>
                </span>
              </div>
              <span class="log-source">{{ shortSource(change.source) }}</span>
            </li>
          </ol>
        </div>

        <div class="rail-divider">
          <span class="rail-tag">DEVICE SNAPSHOT</span>
          <div class="snapshot-tabs" role="tablist" aria-label="状态快照类型">
            <button
              type="button"
              role="tab"
              :aria-selected="snapshotTab === 'dock'"
              :class="{ active: snapshotTab === 'dock' }"
              @click="switchSnapshot('dock')"
            >
              机场
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="snapshotTab === 'drone'"
              :class="{ active: snapshotTab === 'drone' }"
              @click="switchSnapshot('drone')"
            >
              飞机
            </button>
          </div>
        </div>

        <div class="snapshot-body">
          <p v-if="snapshotError" class="inline-error" role="alert">{{ snapshotError }}</p>
          <p v-else-if="loading.snapshot" class="empty-hint compact">正在调用 SDK 获取状态快照…</p>
          <p v-else-if="!snapshotRows.length" class="empty-hint compact">没有可用的状态快照</p>
          <details v-for="row in snapshotRows" :key="row.sn" class="snapshot-card">
            <summary>
              <span class="status-led" :class="row.online ? 'is-online' : 'is-offline'"></span>
              <span class="snapshot-name">{{ deviceName(row.sn) }}</span>
              <span class="mono snapshot-model">{{ row.modelName || row.modelKey || '—' }}</span>
            </summary>
            <dl class="snapshot-grid">
              <div v-for="(value, key) in row.properties" :key="key">
                <dt>{{ snapshotLabel(key) }}</dt>
                <dd class="mono">{{ formatSnapshotValue(value) }}</dd>
              </div>
            </dl>
          </details>
        </div>
      </section>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  DEVICE_EVENT_STREAM_URL,
  fetchDockSnapshots,
  fetchDroneSnapshots,
  fetchDeviceDetail,
  fetchDevices,
  fetchDeviceOsd,
  fetchDeviceOsdChanges,
  fetchDeviceTree
} from '../api'

const tree = ref([])
const devices = ref([])
const treeError = ref('')
const detail = ref(null)
const detailError = ref('')
const osd = ref(null)
const changes = ref([])
const selectedSn = ref('')
const keyword = ref('')
const expanded = ref(new Set())
const copied = ref(false)
const now = ref(Date.now())

const snapshotTab = ref('dock')
const snapshotRows = ref([])
const snapshotError = ref('')
const sseState = ref('connecting')
const lastEventAt = ref(0)

const loading = reactive({
  tree: false,
  detail: false,
  osd: false,
  snapshot: false
})

const classLabels = {
  airport: '机场 / 机巢',
  dock: '机场 / 机巢',
  drone: '飞行器',
  payload: '负载',
  rc: '遥控器',
  remote_controller: '遥控器'
}

const snapshotLabels = {
  accTime: '累计运行',
  acdcPowerInput: 'AC/DC 输入功率',
  electricSupplyVoltage: '市电电压',
  workingVoltage: '工作电压',
  workingCurrent: '工作电流',
  environmentTemperature: '环境温度',
  temperature: '舱内温度',
  humidity: '湿度',
  rainfall: '降雨',
  jobNumber: '作业次数',
  poeLinkStatus: 'PoE 链路',
  poePowerOutput: 'PoE 输出',
  'networkState.type': '网络类型',
  'networkState.quality': '网络质量',
  'networkState.rate': '网络速率',
  'positionState.gpsNumber': 'GPS 星数',
  'positionState.rtkNumber': 'RTK 星数',
  'positionState.fixed': '定位固定',
  'positionState.quality': '定位精度',
  'positionState.calibration': '标定状态',
  'alternateLandPoint.configured': '备降点已配置',
  'alternateLandPoint.latitude': '备降点纬度',
  'alternateLandPoint.longitude': '备降点经度',
  'alternateLandPoint.height': '备降点高度',
  'alternateLandPoint.safeLandHeight': '安全降落高度',
  'backupBattery.switchState': '备用电池开关',
  'backupBattery.temperature': '备用电池温度',
  'backupBattery.voltage': '备用电池电压',
  'tiltAngle.valid': '倾角有效',
  'tiltAngle.value': '机场倾角',
  'airConditioner.state': '空调状态',
  'airConditioner.switchTime': '空调切换时间',
  heightLimit: '限高',
  homeDistance: '距返航点',
  homeLatitude: '返航点纬度',
  homeLongitude: '返航点经度',
  horizontalSpeed: '水平速度',
  verticalSpeed: '垂直速度',
  modeCode: '模式码',
  modeCodeReason: '模式原因',
  nightLightsState: '夜航灯',
  remainingPowerForReturnHome: '返航剩余电量',
  lowBatteryWarningThreshold: '低电告警阈值',
  seriousLowBatteryWarningThreshold: '严重低电阈值',
  totalFlightDistance: '累计里程',
  totalFlightSorties: '累计架次',
  totalFlightTime: '累计飞行时间',
  'battery.capacityPercent': '电池电量',
  'battery.landingPower': '降落电量',
  'battery.remainFlightTime': '剩余飞行时间',
  'battery.remainJobTime': '剩余作业时间',
  'battery.returnHomePower': '返航电量',
  'storage.total': '存储总量',
  'storage.used': '已用存储',
  'obstacleAvoidance.horizon': '水平避障',
  'obstacleAvoidance.upside': '上方避障',
  'obstacleAvoidance.downside': '下方避障',
  'distanceLimitStatus.state': '距离限制状态',
  'distanceLimitStatus.distanceLimit': '距离限制',
  'distanceLimitStatus.nearDistanceLimit': '接近距离限制'
}

let sse = null
let timers = []

const dockCount = computed(() => devices.value.filter((item) => isDock(item.deviceClass)).length)
const droneCount = computed(() => devices.value.filter((item) => !isDock(item.deviceClass)).length)

const deviceRows = computed(() => flatten(tree.value))
const visibleRows = computed(() => {
  const word = keyword.value.toLowerCase()
  if (!word) {
    return deviceRows.value.filter((row) => row.depth === 0 || expanded.value.has(row.parentSn))
  }
  return deviceRows.value.filter((row) => {
    return (
      (row.name || '').toLowerCase().includes(word) || (row.sn || '').toLowerCase().includes(word)
    )
  })
})

const selectedRow = computed(() => deviceRows.value.find((row) => row.sn === selectedSn.value))
const isSelectedOnline = computed(() => {
  const row = detail.value
  return row ? row.online : selectedRow.value?.online
})
const osdFields = computed(() => {
  const order = { 'dock-osd': 0, 'drone-osd': 1, 'device-state': 2 }
  return [...(osd.value?.fields || [])].sort((a, b) => {
    const sourceDiff = (order[a.source] ?? 9) - (order[b.source] ?? 9)
    if (sourceDiff !== 0) return sourceDiff
    return a.label.localeCompare(b.label, 'zh-Hans-CN')
  })
})

const linkState = computed(() => {
  if (sseState.value === 'open') {
    return { className: 'is-live', label: '实时事件流已连接' }
  }
  if (sseState.value === 'error') {
    return { className: 'is-stale', label: '事件流中断 · 轮询兜底' }
  }
  return { className: 'is-linking', label: '事件流连接中' }
})

function flatten(nodes, depth = 0, parentSn = null, out = []) {
  for (const node of nodes || []) {
    const children = node.children || []
    out.push({ ...node, depth, parentSn, hasChildren: children.length > 0, classKind: isDock(node.deviceClass) ? 'dock' : 'drone' })
    if (children.length) {
      flatten(children, depth + 1, node.sn, out)
    }
  }
  return out
}

function expandAll() {
  const set = new Set()
  for (const row of deviceRows.value) {
    if (row.hasChildren) set.add(row.sn)
  }
  expanded.value = set
}

function collapseAll() {
  expanded.value = new Set()
}

function toggleExpand(sn) {
  const next = new Set(expanded.value)
  if (next.has(sn)) next.delete(sn)
  else next.add(sn)
  expanded.value = next
}

function isDock(deviceClass) {
  return deviceClass === 'airport' || deviceClass === 'dock'
}

function classLabel(deviceClass) {
  return classLabels[deviceClass] || deviceClass || '—'
}

async function refreshAll() {
  loading.tree = true
  treeError.value = ''
  try {
    const [nextTree, nextDevices] = await Promise.all([fetchDeviceTree(), fetchDevices()])
    tree.value = nextTree || []
    devices.value = nextDevices || []
    if (!expanded.value.size) expandAll()
    if (!selectedSn.value && deviceRows.value.length) {
      await selectDevice(deviceRows.value[0].sn)
    } else if (selectedSn.value) {
      await loadDetail(selectedSn.value, false)
    }
  } catch (error) {
    treeError.value = error?.message || String(error)
  } finally {
    loading.tree = false
  }
}

async function selectDevice(sn) {
  if (!sn) return
  if (selectedSn.value !== sn) {
    changes.value = []
    osd.value = null
    detail.value = null
    detailError.value = ''
  }
  selectedSn.value = sn
  await Promise.all([loadDetail(sn), loadOsd(sn), loadChanges(sn, 0)])
}

async function loadDetail(sn, showLoading = true) {
  if (!sn) return
  if (showLoading) loading.detail = true
  detailError.value = ''
  try {
    detail.value = await fetchDeviceDetail(sn)
  } catch (error) {
    detailError.value = `设备详情读取失败：${error?.message || error}`
  } finally {
    if (showLoading) loading.detail = false
  }
}

async function loadOsd(sn) {
  if (!sn) return
  loading.osd = true
  try {
    osd.value = await fetchDeviceOsd(sn)
  } catch {
    osd.value = null
  } finally {
    loading.osd = false
  }
}

async function loadChanges(sn, since) {
  if (!sn) return
  try {
    const page = await fetchDeviceOsdChanges(sn, since)
    if (page?.items?.length) {
      const merged = [...page.items.reverse(), ...changes.value]
      const seen = new Set()
      changes.value = merged
        .filter((item) => {
          if (seen.has(item.seq)) return false
          seen.add(item.seq)
          return true
        })
        .slice(0, 240)
    }
  } catch {
    // 事件流可用时允许静默失败
  }
}

async function switchSnapshot(tab) {
  if (snapshotTab.value === tab && snapshotRows.value.length) return
  snapshotTab.value = tab
  loading.snapshot = true
  snapshotError.value = ''
  snapshotRows.value = []
  try {
    snapshotRows.value =
      tab === 'dock' ? await fetchDockSnapshots() : await fetchDroneSnapshots()
  } catch (error) {
    snapshotError.value = `状态快照读取失败：${error?.message || error}`
  } finally {
    loading.snapshot = false
  }
}

function applyOsdEvent(change) {
  lastEventAt.value = Date.now()
  if (!change || change.sn !== selectedSn.value) return
  const existing = changes.value.find((item) => item.seq === change.seq)
  if (!existing) {
    changes.value = [change, ...changes.value].slice(0, 240)
  }
  if (!osd.value) {
    osd.value = { sn: change.sn, online: selectedRow.value?.online ?? false, updatedAt: change.at, changeCount: 0, fields: [] }
  }
  const fields = [...(osd.value.fields || [])]
  const index = fields.findIndex((field) => field.key === change.key)
  const next = {
    key: change.key,
    label: change.label,
    value: change.value,
    unit: change.unit,
    updatedAt: change.at,
    source: change.source
  }
  if (index >= 0) fields[index] = next
  else fields.push(next)
  osd.value = {
    ...osd.value,
    online: selectedRow.value?.online ?? osd.value.online,
    updatedAt: change.at,
    changeCount: (osd.value.changeCount || 0) + 1,
    fields
  }
}

function openStream() {
  if (typeof EventSource === 'undefined') {
    sseState.value = 'error'
    return
  }
  sseState.value = 'connecting'
  sse = new EventSource(DEVICE_EVENT_STREAM_URL)

  sse.addEventListener('ready', () => {
    sseState.value = 'open'
    lastEventAt.value = Date.now()
  })
  sse.addEventListener('ping', () => {
    sseState.value = 'open'
    lastEventAt.value = Date.now()
  })
  sse.addEventListener('osd', (event) => {
    sseState.value = 'open'
    try {
      applyOsdEvent(JSON.parse(event.data))
    } catch {
      // 忽略无法解析的帧
    }
  })
  sse.addEventListener('device', handleDeviceEvent)
  sse.addEventListener('topo-change', handleTopoEvent)
  sse.addEventListener('device-change', handleTopoEvent)
  sse.onerror = () => {
    sseState.value = 'error'
  }
}

let refreshQueued = false
function handleDeviceEvent() {
  scheduleRefresh()
}
function handleTopoEvent() {
  scheduleRefresh()
}
function scheduleRefresh() {
  if (refreshQueued) return
  refreshQueued = true
  setTimeout(async () => {
    refreshQueued = false
    try {
      const [nextTree, nextDevices] = await Promise.all([fetchDeviceTree(), fetchDevices()])
      tree.value = nextTree || []
      devices.value = nextDevices || []
    } catch {
      // 保持上一份快照
    }
  }, 400)
}

function closeStream() {
  if (sse) {
    sse.close()
    sse = null
  }
}

async function copySn(sn) {
  if (!sn) return
  try {
    await navigator.clipboard.writeText(sn)
    copied.value = true
    setTimeout(() => {
      copied.value = false
    }, 1600)
  } catch {
    copied.value = false
  }
}

function deviceName(sn) {
  const row = devices.value.find((item) => item.sn === sn)
  return row?.name || sn
}

function snapshotLabel(key) {
  return snapshotLabels[key] || key
}

function formatSnapshotValue(value) {
  if (value == null) return '—'
  if (typeof value === 'number') return Number.isInteger(value) ? String(value) : String(round(value, 3))
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
}

function formatCoord(lat, lng) {
  if (lat == null || lng == null) return '—'
  return `${round(lat, 6)}, ${round(lng, 6)}`
}

function round(value, digits = 2) {
  if (value == null || !Number.isFinite(Number(value))) return value
  return Number(Number(value).toFixed(digits))
}

function timeAgo(timestamp) {
  if (!timestamp) return '暂无上报'
  const diff = Math.max(0, now.value - timestamp)
  if (diff < 1_000) return '刚刚'
  if (diff < 60_000) return `${Math.floor(diff / 1000)} 秒前`
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  return `${Math.floor(diff / 3_600_000)} 小时前`
}

function clockTime(timestamp) {
  if (!timestamp) return '--:--:--'
  return new Date(timestamp).toLocaleTimeString('zh-CN', { hour12: false })
}

function shortSource(source) {
  if (source === 'dock-osd') return 'DOCK'
  if (source === 'drone-osd') return 'DRONE'
  if (source === 'device-state') return 'STATE'
  return source || '—'
}

const sdkStatusLabel = computed(() => (treeError.value ? '异常' : '已连接'))

onMounted(() => {
  refreshAll()
  openStream()
  timers.push(setInterval(() => (now.value = Date.now()), 1000))
  timers.push(
    setInterval(() => {
      if (selectedSn.value && sseState.value !== 'open') {
        loadOsd(selectedSn.value)
      }
    }, 6000)
  )
})

onBeforeUnmount(() => {
  closeStream()
  timers.forEach((timer) => clearInterval(timer))
  timers = []
})
</script>

<style scoped>
.device-view {
  gap: 16px;
}

.device-header-tools {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.link-badge {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 7px 12px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: rgba(13, 23, 40, 0.7);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.08em;
}

.link-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--muted);
}

.link-badge.is-live {
  border-color: rgba(46, 230, 214, 0.4);
  color: var(--accent-2);
}

.link-badge.is-live .link-dot {
  background: var(--accent-2);
  box-shadow: 0 0 10px rgba(46, 230, 214, 0.8);
}

.link-badge.is-stale {
  border-color: rgba(245, 185, 66, 0.4);
  color: var(--warn);
}

.link-badge.is-stale .link-dot {
  background: var(--warn);
}

.link-badge.is-linking .link-dot {
  animation: pulse 1.4s ease-in-out infinite;
}

.ghost-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 8px 14px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: rgba(13, 23, 40, 0.72);
  color: var(--text-soft);
  font-size: 12px;
  cursor: pointer;
  transition: border-color 0.18s ease, color 0.18s ease;
}

.ghost-btn:hover:not(:disabled) {
  border-color: var(--border-strong);
  color: var(--text);
}

.ghost-btn:disabled {
  opacity: 0.55;
  cursor: progress;
}

.console-alert {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 16px;
  border: 1px solid rgba(255, 51, 51, 0.4);
  border-radius: 10px;
  background: var(--danger-soft);
  color: #ffb3b3;
  font-size: 12.5px;
}

.console-alert span {
  flex: 1;
  color: var(--text-soft);
}

.device-console {
  display: grid;
  grid-template-columns: minmax(232px, 0.82fr) minmax(0, 2fr) minmax(272px, 1fr);
  gap: 14px;
  min-height: calc(100vh - 258px);
}

.device-tree-panel,
.device-log-panel {
  min-height: 620px;
}

.tree-toolbar {
  display: flex;
  gap: 6px;
  padding: 10px 10px 8px;
  border-bottom: 1px solid rgba(40, 58, 88, 0.55);
}

.tree-search {
  display: flex;
  align-items: center;
  gap: 7px;
  flex: 1;
  min-width: 0;
  padding: 0 9px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: rgba(6, 11, 22, 0.6);
  color: var(--muted);
}

.tree-search input {
  width: 100%;
  padding: 7px 0;
  border: 0;
  background: transparent;
  color: var(--text);
  font-size: 12px;
  outline: none;
}

.tree-search input::placeholder {
  color: #5d7395;
}

.icon-btn {
  display: grid;
  place-items: center;
  width: 30px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: rgba(13, 23, 40, 0.7);
  color: var(--muted);
  cursor: pointer;
}

.icon-btn:hover {
  color: var(--accent);
  border-color: var(--border-strong);
}

.tree-body {
  flex: 1;
  overflow-y: auto;
  padding: 6px;
  scrollbar-width: thin;
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 8px 8px calc(8px + var(--depth, 0) * 14px);
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--text-soft);
  text-align: left;
  cursor: pointer;
  transition: background 0.16s ease, border-color 0.16s ease;
}

.tree-node:hover {
  background: rgba(74, 168, 255, 0.07);
}

.tree-node.is-active {
  border-color: rgba(74, 168, 255, 0.42);
  background: linear-gradient(90deg, rgba(74, 168, 255, 0.16), rgba(74, 168, 255, 0.04));
  color: var(--text);
}

.tree-node.is-offline .tree-name {
  color: var(--muted);
}

.tree-toggle {
  display: grid;
  place-items: center;
  width: 14px;
  height: 14px;
  border: 1px solid var(--border);
  border-radius: 3px;
  color: var(--muted);
  font-size: 10px;
  line-height: 1;
}

.tree-toggle.is-leaf {
  border-color: transparent;
}

.tree-glyph {
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  border-radius: 5px;
  color: var(--accent);
  background: rgba(74, 168, 255, 0.08);
}

.tree-glyph.is-drone {
  color: var(--accent-2);
  background: rgba(46, 230, 214, 0.08);
}

.tree-glyph svg {
  width: 15px;
  height: 15px;
}

.tree-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

.tree-name {
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-sn {
  overflow: hidden;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-state {
  flex-shrink: 0;
  padding: 2px 5px;
  border-radius: 3px;
  background: rgba(138, 160, 192, 0.12);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 8.5px;
}

.tree-state.is-online {
  background: rgba(46, 230, 214, 0.12);
  color: var(--accent-2);
}

.tree-foot {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 12px;
  border-top: 1px solid rgba(40, 58, 88, 0.55);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9px;
}

.device-main {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.console-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: linear-gradient(180deg, rgba(13, 23, 40, 0.94), rgba(7, 15, 28, 0.96));
  box-shadow: 0 16px 38px rgba(0, 0, 0, 0.35);
}

.console-panel::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    linear-gradient(var(--accent), var(--accent)) 8px 0 / 16px 1px no-repeat,
    linear-gradient(var(--accent), var(--accent)) 0 8px / 1px 16px no-repeat,
    linear-gradient(var(--accent), var(--accent)) calc(100% - 8px) 100% / 16px 1px no-repeat,
    linear-gradient(var(--accent), var(--accent)) 100% calc(100% - 8px) / 1px 16px no-repeat;
  opacity: 0.45;
}

.detail-panel {
  flex-shrink: 0;
  padding: 16px 18px;
  gap: 12px;
}

.detail-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.detail-eyebrow {
  color: var(--accent-2);
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.18em;
}

.detail-title h2 {
  margin: 5px 0 6px;
  font-size: 19px;
  font-weight: 650;
}

.detail-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  color: var(--muted);
  font-size: 11.5px;
}

.detail-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(148px, 1fr));
  gap: 10px 16px;
  margin: 0;
}

.detail-grid div {
  min-width: 0;
}

.detail-grid dt {
  margin-bottom: 3px;
  color: var(--muted);
  font-size: 10px;
  letter-spacing: 0.08em;
}

.detail-grid dd {
  margin: 0;
  overflow: hidden;
  color: var(--text);
  font-size: 12.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mono {
  font-family: var(--font-mono);
}

.copy-btn {
  margin-left: 8px;
  padding: 1px 6px;
  border: 1px solid var(--border);
  border-radius: 3px;
  background: transparent;
  color: var(--muted);
  font-size: 9px;
  cursor: pointer;
}

.copy-btn:hover {
  color: var(--accent);
  border-color: var(--border-strong);
}

.inline-error {
  margin: 0;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--danger-soft);
  color: #ffb3b3;
  font-size: 11.5px;
}

.subdevice-block h3 {
  margin: 0 0 8px;
  color: var(--muted);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.1em;
}

.subdevice-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.subdevice-row {
  display: grid;
  grid-template-columns: 10px 1.4fr 1fr 1fr;
  align-items: center;
  gap: 10px;
  padding: 6px 9px;
  border: 1px solid rgba(40, 58, 88, 0.55);
  border-radius: 6px;
  background: rgba(6, 11, 22, 0.4);
  font-size: 11.5px;
}

.sub-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.osd-panel {
  flex: 1;
  min-height: 260px;
}

.panel-line {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  padding: 13px 16px 10px;
  border-bottom: 1px solid rgba(40, 58, 88, 0.55);
}

.panel-line h2 {
  margin: 4px 0 0;
  font-size: 14px;
  font-weight: 600;
}

.osd-summary {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9.5px;
}

.osd-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
  gap: 8px;
  padding: 12px;
  overflow-y: auto;
}

.osd-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 9px 10px;
  border: 1px solid rgba(40, 58, 88, 0.6);
  border-radius: 7px;
  background: rgba(6, 11, 22, 0.42);
}

.osd-label {
  color: var(--muted);
  font-size: 10px;
  letter-spacing: 0.04em;
}

.osd-value {
  overflow: hidden;
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 16px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.osd-value em {
  margin-left: 3px;
  color: var(--muted);
  font-size: 10px;
  font-style: normal;
  font-weight: 400;
}

.osd-foot {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  color: #5d7395;
  font-family: var(--font-mono);
  font-size: 8.5px;
}

.osd-source {
  color: var(--accent-2);
  opacity: 0.65;
}

.device-log-panel {
  overflow: hidden;
}

.log-body {
  flex: 1;
  min-height: 180px;
  overflow-y: auto;
  padding: 6px 8px;
}

.log-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.log-row {
  display: grid;
  grid-template-columns: 56px minmax(0, 1fr) 38px;
  align-items: center;
  gap: 7px;
  padding: 5px 6px;
  border-bottom: 1px dashed rgba(40, 58, 88, 0.45);
  font-size: 11px;
}

.log-time {
  color: #5d7395;
  font-family: var(--font-mono);
  font-size: 9px;
}

.log-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.log-label {
  color: var(--muted);
  font-size: 9.5px;
}

.log-value {
  overflow: hidden;
  color: var(--text);
  font-family: var(--font-mono);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.log-value em {
  margin-left: 2px;
  color: var(--muted);
  font-size: 9px;
  font-style: normal;
}

.log-prev {
  color: #5d7395;
}

.log-source {
  color: var(--accent-2);
  font-family: var(--font-mono);
  font-size: 8px;
  opacity: 0.6;
  text-align: right;
}

.rail-divider {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 12px 7px;
  border-top: 1px solid rgba(40, 58, 88, 0.55);
}

.snapshot-tabs {
  display: flex;
  gap: 4px;
}

.snapshot-tabs button {
  padding: 3px 9px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: transparent;
  color: var(--muted);
  font-size: 10px;
  cursor: pointer;
}

.snapshot-tabs button.active {
  border-color: rgba(74, 168, 255, 0.45);
  background: rgba(74, 168, 255, 0.12);
  color: var(--accent);
}

.snapshot-body {
  max-height: 260px;
  overflow-y: auto;
  padding: 0 8px 10px;
}

.snapshot-card {
  margin-bottom: 6px;
  border: 1px solid rgba(40, 58, 88, 0.55);
  border-radius: 6px;
  background: rgba(6, 11, 22, 0.4);
}

.snapshot-card summary {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 7px 9px;
  cursor: pointer;
  font-size: 11px;
  list-style: none;
}

.snapshot-card summary::-webkit-details-marker {
  display: none;
}

.snapshot-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.snapshot-model {
  color: var(--muted);
  font-size: 9px;
}

.snapshot-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 6px;
  margin: 0;
  padding: 4px 9px 9px;
}

.snapshot-grid dt {
  color: var(--muted);
  font-size: 9px;
}

.snapshot-grid dd {
  margin: 1px 0 0;
  overflow: hidden;
  color: var(--text-soft);
  font-size: 10.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.empty-panel {
  flex: 1;
  min-height: 300px;
  display: grid;
  place-items: center;
}

.empty-hint {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 9px;
  padding: 32px 18px;
  color: var(--muted);
  font-size: 12px;
  text-align: center;
}

.empty-hint.compact {
  padding: 18px 12px;
}

.empty-pulse {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 12px rgba(74, 168, 255, 0.8);
  animation: pulse 1.6s ease-in-out infinite;
}

.status-led {
  display: inline-block;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #5d7395;
}

.status-led.is-online {
  background: var(--accent-2);
  box-shadow: 0 0 8px rgba(46, 230, 214, 0.7);
  animation: pulse 2.2s ease-in-out infinite;
}

.status-led.is-offline {
  background: #46597a;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}

@media (max-width: 1280px) {
  .device-console {
    grid-template-columns: minmax(220px, 0.9fr) minmax(0, 1.7fr);
  }

  .device-log-panel {
    grid-column: 1 / -1;
    min-height: 340px;
  }
}

@media (max-width: 900px) {
  .device-console {
    grid-template-columns: 1fr;
  }

  .device-tree-panel {
    min-height: 320px;
  }
}
</style>
