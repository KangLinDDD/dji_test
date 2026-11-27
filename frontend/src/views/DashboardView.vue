<template>
  <div class="module-view dashboard-view">
    <header class="console-header">
      <div class="console-heading">
        <span class="console-eyebrow">
          <i class="console-signal" aria-hidden="true"></i>
          MISSION CONTROL · LIVE OPERATIONS
        </span>
        <h1>
          <span class="console-title-main">数据看板</span>
          <span class="console-title-sep" aria-hidden="true">//</span>
          <span class="console-title-sub">战术态势</span>
        </h1>
        <p>基于 FlightHub SDK 实时统计机场与飞机在线状态，并在地图上标注设备位置。</p>
      </div>
      <div class="console-controls">
        <div class="console-clock" aria-hidden="true">
          <span>LOCAL TIME</span>
          <strong>{{ clock }}</strong>
        </div>
        <div class="dashboard-toolbar">
          <span class="sdk-pill" :class="`is-${statusMeta.tone}`" :title="overview.sdkVersion ? `FlightHub SDK ${overview.sdkVersion}` : 'FlightHub SDK'">
            <span class="sdk-dot" aria-hidden="true"></span>
            {{ statusMeta.label }}
          </span>
          <span v-if="isStale" class="stale-pill" role="status">数据延迟 {{ staleSeconds }}s</span>
          <button
            type="button"
            class="refresh-btn auto-btn"
            :aria-pressed="autoRefresh"
            :title="autoRefresh ? '暂停自动刷新' : '恢复自动刷新'"
            @click="toggleAutoRefresh"
          >
            <svg v-if="autoRefresh" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M9 5v14M15 5v14" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M8 5.5v13l11-6.5-11-6.5Z" />
            </svg>
            {{ autoRefresh ? '自动刷新' : '已暂停' }}
          </button>
          <button type="button" class="refresh-btn" :disabled="refreshing" :aria-busy="refreshing" @click="load">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" :class="{ spinning: refreshing }" aria-hidden="true">
              <path d="M20 11a8 8 0 1 0-2.3 6.3" />
              <path d="M20 5v6h-6" />
            </svg>
            {{ refreshing ? '同步中' : '刷新' }}
          </button>
        </div>
      </div>
      <p class="sr-only" role="status" aria-live="polite" aria-atomic="true">{{ liveSummary }}</p>
    </header>

    <div class="console-frame">
      <span class="frame-corner is-tl" aria-hidden="true"></span>
      <span class="frame-corner is-tr" aria-hidden="true"></span>
      <span class="frame-corner is-bl" aria-hidden="true"></span>
      <span class="frame-corner is-br" aria-hidden="true"></span>

      <div v-if="errorText" class="dashboard-alert" :class="{ 'is-blocking': !hasSync }" role="alert">
        <span class="alert-icon">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 3 2.8 19.5h18.4L12 3Z" />
            <path d="M12 9v4.5" />
            <path d="M12 17h.01" />
          </svg>
        </span>
        <div class="alert-copy">
          <strong>{{ hasSync ? 'SDK 数据同步异常，当前展示最近一次成功快照' : '暂时无法获取真实设备数据' }}</strong>
          <p>{{ errorText }}</p>
        </div>
        <button type="button" class="alert-retry" @click="load">重试</button>
      </div>

      <div class="console-grid">
        <aside class="vitals-rail" aria-labelledby="vitals-title">
          <section class="rail-panel">
            <div class="rail-head">
              <div class="rail-head-copy">
                <span class="rail-tag">SYS VITALS</span>
                <h2 id="vitals-title" class="rail-title">系统状态</h2>
              </div>
              <span class="rail-index">01</span>
            </div>
            <div class="availability">
              <div
                class="availability-ring"
                :style="{ '--rate': hasSync ? onlineRate : 0 }"
                role="img"
                :aria-label="hasSync ? `综合在线率 ${onlineRate}%，${onlineTotal} 台在线，共 ${deviceTotal} 台` : '等待首次同步'"
              >
                <span class="ring-core">
                  <strong>{{ hasSync ? onlineRate : '—' }}<em v-if="hasSync">%</em></strong>
                  <small>ONLINE</small>
                </span>
              </div>
              <div class="availability-copy">
                <span class="availability-label">综合在线率</span>
                <strong>{{ hasSync ? `${onlineTotal} / ${deviceTotal}` : '— / —' }}<em> 台在线</em></strong>
                <span class="availability-state" :class="{ 'is-stale': isStale, 'is-live': hasSync && !isStale }">
                  {{ !hasSync ? '等待链路建立' : isStale ? '数据链路延迟' : '数据链路正常' }}
                </span>
              </div>
            </div>
            <ul class="vital-list">
              <li
                v-for="kpi in kpis"
                :key="kpi.key"
                class="vital-item"
                :class="`tone-${kpi.tone}`"
                :aria-label="hasSync ? kpi.ariaLabel : `${kpi.label}，等待首次同步`"
              >
                <div class="vital-top">
                  <span class="vital-code">{{ kpi.code }}</span>
                  <span class="vital-label">{{ kpi.label }}</span>
                  <span class="vital-value">
                    <strong>{{ hasSync ? kpi.value : '—' }}</strong>
                    <em>/{{ hasSync ? kpi.total : '—' }}</em>
                  </span>
                </div>
                <span class="vital-meter" aria-hidden="true">
                  <i v-for="n in 10" :key="n" :class="{ on: hasSync && n <= kpi.segments }"></i>
                </span>
              </li>
            </ul>
          </section>

          <section class="rail-panel link-panel" aria-labelledby="link-title">
            <div class="rail-head">
              <div class="rail-head-copy">
                <span class="rail-tag">DATA LINK</span>
                <h2 id="link-title" class="rail-title">链路信息</h2>
              </div>
              <span class="rail-index">02</span>
            </div>
            <dl class="link-grid">
              <div>
                <dt>SDK</dt>
                <dd :title="overview.sdkVersion || '未知'">{{ overview.sdkVersion || '—' }}</dd>
              </div>
              <div>
                <dt>LINK</dt>
                <dd :class="{ 'is-live': overview.status === 'READY' }">{{ statusMeta.label }}</dd>
              </div>
              <div>
                <dt>INTERVAL</dt>
                <dd>{{ intervalSeconds }}s</dd>
              </div>
              <div>
                <dt>TRACKED</dt>
                <dd>{{ devicesWithPosition.length }} / {{ devices.length }}</dd>
              </div>
            </dl>
            <div class="link-wave" :class="{ 'is-idle': !hasSync, 'is-stale': isStale }" aria-hidden="true">
              <i
                v-for="(height, index) in SIGNAL_BARS"
                :key="index"
                :style="{ height: height + '%', animationDelay: index * 0.08 + 's' }"
              ></i>
            </div>
            <div class="link-foot">
              <span>{{ isStale ? `DELAY ${staleSeconds}S` : hasSync ? 'LINK STABLE' : 'LINK PENDING' }}</span>
              <span>{{ formatTime(overview.lastSyncAt) }}</span>
            </div>
          </section>
        </aside>

        <section class="console-panel tactical-panel" aria-labelledby="tactical-title">
          <div class="tactical-head">
            <div class="tactical-title">
              <span class="panel-eyebrow">TACTICAL VIEW · GEOSPATIAL</span>
              <h2 id="tactical-title">设备分布</h2>
            </div>
            <div class="tactical-meta">
              <span class="live-chip" :class="{ 'is-stale': isStale, 'is-pending': !hasSync }">
                <i aria-hidden="true"></i>{{ !hasSync ? 'LINKING' : isStale ? 'STALE FEED' : 'LIVE FEED' }}
              </span>
              <div class="map-legend">
                <span><i class="legend-dot is-airport"></i>机场</span>
                <span><i class="legend-dot is-drone"></i>飞机</span>
                <span><i class="legend-dot is-offline"></i>离线</span>
              </div>
            </div>
          </div>
          <div class="map-wrap">
            <div
              ref="mapEl"
              class="map-canvas"
              role="region"
              aria-label="设备位置地图"
              aria-describedby="map-help"
            ></div>
            <p id="map-help" class="sr-only">
              地图仅显示已上报实时位置的设备，完整设备状态与坐标请查看右侧设备列表。
            </p>
            <div class="map-hud" aria-hidden="true">
              <span class="hud-corner is-tl"></span>
              <span class="hud-corner is-tr"></span>
              <span class="hud-corner is-bl"></span>
              <span class="hud-corner is-br"></span>
              <span class="hud-crosshair"></span>
              <span class="hud-sweep"></span>
              <div class="hud-readout">
                <span>LAT <b>{{ mapCenter.lat.toFixed(3) }}</b></span>
                <span>LON <b>{{ mapCenter.lng.toFixed(3) }}</b></span>
                <span>ZOOM <b>{{ mapZoom }}</b></span>
              </div>
              <div class="hud-tracks">TRACKS <b>{{ devicesWithPosition.length }}</b> / {{ devices.length }}</div>
            </div>
            <div v-if="!devicesWithPosition.length" class="map-empty">
              <span class="map-empty-icon">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M12 21s7-5.6 7-11a7 7 0 1 0-14 0c0 5.4 7 11 7 11Z" />
                  <circle cx="12" cy="10" r="2.5" />
                </svg>
              </span>
              <strong>{{ errorText && !hasSync ? '底座连接中断' : devices.length ? '暂无实时位置' : '等待设备数据' }}</strong>
              <span v-if="errorText && !hasSync">恢复连接后自动加载设备位置。</span>
              <span v-else-if="devices.length">离线设备不会上报位置，待其上线后会自动标注。</span>
              <span v-else>正在从 FlightHub 底座读取设备列表。</span>
            </div>
          </div>
          <div class="map-foot">
            <span>仅标注已上报实时位置的设备 · 底图 © Esri</span>
            <span class="map-foot-status" :class="{ 'is-stale': isStale, 'is-live': hasSync && !isStale }">
              <i aria-hidden="true"></i>{{ isStale ? 'STALE' : hasSync ? 'SYNCED' : 'AWAITING' }} · {{ intervalSeconds }}S
            </span>
            <span>已定位 {{ devicesWithPosition.length }} / {{ devices.length }} 台</span>
          </div>
        </section>

        <aside class="roster-rail" aria-labelledby="roster-title">
          <section class="rail-panel roster-panel">
            <div class="rail-head">
              <div class="rail-head-copy">
                <span class="rail-tag">TARGET ROSTER</span>
                <h2 id="roster-title" class="rail-title">设备状态</h2>
              </div>
              <span class="rail-index">{{ devices.length }} UNITS</span>
            </div>
            <div class="device-groups">
              <div v-for="group in deviceGroups" :key="group.key" class="device-group">
                <div class="group-head">
                  <span class="group-label">{{ group.label }}</span>
                  <span class="group-count">
                    <i class="group-dot is-online" aria-hidden="true"></i>{{ group.online }} 在线
                    <i class="group-dot is-offline" aria-hidden="true"></i>{{ group.offline }} 离线
                  </span>
                </div>
                <ul class="device-list">
                  <li v-for="device in group.items" :key="device.sn">
                    <button
                      type="button"
                      class="device-row"
                      :class="{ 'has-position': hasPosition(device), 'is-focused': focusedSn === device.sn }"
                      :aria-label="deviceAriaLabel(device)"
                      :aria-disabled="!hasPosition(device)"
                      :tabindex="hasPosition(device) ? 0 : -1"
                      :title="hasPosition(device) ? '在地图上定位该设备' : '该设备暂无实时位置'"
                      @click="focusDevice(device)"
                    >
                      <span class="status-led" :class="device.online ? 'is-online' : 'is-offline'" aria-hidden="true"></span>
                      <span class="device-info">
                        <span class="device-title">
                          <strong>{{ device.name }}</strong>
                          <em>{{ device.modelName || '未知型号' }}</em>
                        </span>
                        <span class="device-sub" :title="device.sn">{{ device.sn }}</span>
                      </span>
                      <span class="device-meta">
                        <span class="device-state" :class="device.online ? 'is-online' : 'is-offline'">
                          {{ device.online ? '在线' : '离线' }}
                        </span>
                        <span class="device-position">{{ positionLabel(device) }}</span>
                      </span>
                    </button>
                  </li>
                </ul>
                <p v-if="!group.items.length" class="group-empty">
                  {{ hasSync ? '暂无该类设备' : '等待设备列表' }}
                </p>
              </div>
            </div>
            <div class="device-foot">
              <span>FlightHub SDK {{ overview.sdkVersion || '—' }}</span>
              <span>刷新 {{ intervalSeconds }}s</span>
            </div>
          </section>
        </aside>
      </div>

      <footer class="console-ticker" aria-label="系统状态摘要">
        <span class="ticker-prompt" aria-hidden="true">&gt;_</span>
        <span class="ticker-item"><b>SNAPSHOT</b>{{ hasSync ? formatDateTime(overview.lastSyncAt) : '—' }}</span>
        <span class="ticker-sep" aria-hidden="true"></span>
        <span class="ticker-item"><b>SDK</b>{{ overview.sdkVersion || '—' }}</span>
        <span class="ticker-sep" aria-hidden="true"></span>
        <span class="ticker-item"><b>UNITS</b>{{ devices.length }}</span>
        <span class="ticker-sep" aria-hidden="true"></span>
        <span class="ticker-item"><b>TRACKS</b>{{ devicesWithPosition.length }}</span>
        <span class="ticker-sep" aria-hidden="true"></span>
        <span class="ticker-item" :class="{ 'is-warn': isStale || !hasSync }"><b>LINK</b>{{ isStale ? `DELAY ${staleSeconds}S` : hasSync ? 'FRESH' : 'PENDING' }}</span>
        <span class="ticker-cursor" aria-hidden="true"></span>
      </footer>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { fetchDashboardOverview } from '../api/index.js'

const AIRPORT_GLYPH = `
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
    <path d="M4.5 20V9.6L12 4.5l7.5 5.1V20" />
    <path d="M9 20v-5.5h6V20" />
    <path d="M4.5 11.5h15" />
  </svg>`
const DRONE_GLYPH = `
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
    <circle cx="12" cy="12" r="2.2" />
    <path d="m10.4 10.4-3.2-3.2M13.6 10.4l3.2-3.2M10.4 13.6l-3.2 3.2M13.6 13.6l3.2 3.2" />
    <circle cx="5.6" cy="5.6" r="1.9" />
    <circle cx="18.4" cy="5.6" r="1.9" />
    <circle cx="5.6" cy="18.4" r="1.9" />
    <circle cx="18.4" cy="18.4" r="1.9" />
  </svg>`

const STATUS_META = {
  READY: { label: 'SDK 实时连接', tone: 'ready' },
  CONNECTING: { label: '正在连接底座', tone: 'connecting' },
  ERROR: { label: 'SDK 连接异常', tone: 'error' },
  DISABLED: { label: 'SDK 已停用', tone: 'disabled' }
}

const emptyOverview = () => ({
  status: 'CONNECTING',
  sdkVersion: '',
  error: null,
  lastSyncAt: 0,
  generatedAt: 0,
  refreshIntervalMs: 10000,
  airports: { online: 0, offline: 0, total: 0 },
  aircraft: { online: 0, offline: 0, total: 0 },
  devices: []
})

const overview = ref(emptyOverview())
const refreshError = ref('')
const refreshing = ref(false)
const autoRefresh = ref(true)
const focusedSn = ref('')
const mapEl = ref(null)
const mapCenter = ref({ lat: 34.2, lng: 108.9 })
const mapZoom = ref(4)
const clock = ref(formatClock())
const SIGNAL_BARS = [22, 46, 31, 68, 54, 82, 40, 62, 28, 74, 48, 36, 66, 52, 86, 44, 58, 30]

let clockTimer = null
let map = null
let markerLayer = null
let markers = new Map()
let resizeObserver = null
let pollTimer = null
let alive = true
let hasAutoFit = false

const hasSync = computed(() => Number(overview.value.lastSyncAt) > 0)
const statusMeta = computed(() => STATUS_META[overview.value.status] || STATUS_META.CONNECTING)
const errorText = computed(() => refreshError.value || overview.value.error || '')
const staleSeconds = computed(() => {
  const generated = Number(overview.value.generatedAt) || 0
  const synced = Number(overview.value.lastSyncAt) || 0
  return generated > synced ? Math.max(0, Math.round((generated - synced) / 1000)) : 0
})
const isStale = computed(() => {
  if (!hasSync.value) return false
  const interval = Math.max(5000, Number(overview.value.refreshIntervalMs) || 10000)
  return staleSeconds.value * 1000 > Math.max(30000, interval * 3)
})
const onlineTotal = computed(() => overview.value.airports.online + overview.value.aircraft.online)
const deviceTotal = computed(() => overview.value.airports.total + overview.value.aircraft.total)
const onlineRate = computed(() => percentage(onlineTotal.value, deviceTotal.value))
const intervalSeconds = computed(() => Math.round((Number(overview.value.refreshIntervalMs) || 10000) / 1000))
const liveSummary = computed(() => {
  if (!hasSync.value) return '正在连接 FlightHub 底座，等待设备数据。'
  const airports = overview.value.airports
  const aircraft = overview.value.aircraft
  return `机场在线 ${airports.online} 台，离线 ${airports.offline} 台；飞机在线 ${aircraft.online} 台，离线 ${aircraft.offline} 台。`
})
const devices = computed(() => overview.value.devices || [])
const devicesWithPosition = computed(() =>
  devices.value.filter((device) => typeof device.latitude === 'number' && typeof device.longitude === 'number')
)
const airportDevices = computed(() => devices.value.filter(isDock))
const aircraftDevices = computed(() => devices.value.filter((device) => device.deviceClass === 'drone'))
const deviceGroups = computed(() => [
  {
    key: 'airports',
    label: '机场',
    items: airportDevices.value,
    online: overview.value.airports.online,
    offline: overview.value.airports.offline
  },
  {
    key: 'aircraft',
    label: '飞机',
    items: aircraftDevices.value,
    online: overview.value.aircraft.online,
    offline: overview.value.aircraft.offline
  }
])

const kpis = computed(() => {
  const airports = overview.value.airports
  const aircraft = overview.value.aircraft
  return [
    {
      key: 'airport-online',
      kind: 'airport',
      code: 'AP·ON',
      tone: 'online',
      label: '机场在线',
      value: airports.online,
      total: airports.total,
      percent: percentage(airports.online, airports.total),
      segments: Math.round(percentage(airports.online, airports.total) / 10),
      rateLabel: `在线率 ${percentage(airports.online, airports.total)}%`,
      ariaLabel: `机场在线 ${airports.online} 台，共 ${airports.total} 台，在线率 ${percentage(airports.online, airports.total)}%`
    },
    {
      key: 'airport-offline',
      kind: 'airport',
      code: 'AP·OFF',
      tone: 'offline',
      label: '机场离线',
      value: airports.offline,
      total: airports.total,
      percent: percentage(airports.offline, airports.total),
      segments: Math.round(percentage(airports.offline, airports.total) / 10),
      rateLabel: `离线率 ${percentage(airports.offline, airports.total)}%`,
      ariaLabel: `机场离线 ${airports.offline} 台，共 ${airports.total} 台，离线率 ${percentage(airports.offline, airports.total)}%`
    },
    {
      key: 'aircraft-online',
      kind: 'drone',
      code: 'AC·ON',
      tone: 'online',
      label: '飞机在线',
      value: aircraft.online,
      total: aircraft.total,
      percent: percentage(aircraft.online, aircraft.total),
      segments: Math.round(percentage(aircraft.online, aircraft.total) / 10),
      rateLabel: `在线率 ${percentage(aircraft.online, aircraft.total)}%`,
      ariaLabel: `飞机在线 ${aircraft.online} 台，共 ${aircraft.total} 台，在线率 ${percentage(aircraft.online, aircraft.total)}%`
    },
    {
      key: 'aircraft-offline',
      kind: 'drone',
      code: 'AC·OFF',
      tone: 'offline',
      label: '飞机离线',
      value: aircraft.offline,
      total: aircraft.total,
      percent: percentage(aircraft.offline, aircraft.total),
      segments: Math.round(percentage(aircraft.offline, aircraft.total) / 10),
      rateLabel: `离线率 ${percentage(aircraft.offline, aircraft.total)}%`,
      ariaLabel: `飞机离线 ${aircraft.offline} 台，共 ${aircraft.total} 台，离线率 ${percentage(aircraft.offline, aircraft.total)}%`
    }
  ]
})

function percentage(value, total) {
  if (!total) return 0
  return Math.round((value / total) * 100)
}

function isDock(device) {
  return device.deviceClass === 'airport' || device.deviceClass === 'dock'
}

function typeLabel(device) {
  return isDock(device) ? '机场' : '飞机'
}

function hasPosition(device) {
  return typeof device.latitude === 'number' && typeof device.longitude === 'number'
}

function positionLabel(device) {
  if (!hasPosition(device)) return '位置未知'
  return `${device.latitude.toFixed(4)}, ${device.longitude.toFixed(4)}`
}

function deviceAriaLabel(device) {
  const state = device.online ? '在线' : '离线'
  const model = device.modelName || '未知型号'
  const position = hasPosition(device)
    ? `坐标 ${device.latitude.toFixed(4)}, ${device.longitude.toFixed(4)}，按回车在地图上定位`
    : '暂无实时位置'
  return `${state}${typeLabel(device)} ${device.name}，型号 ${model}，编号 ${device.sn}，${position}`
}

function formatClock() {
  return new Date().toLocaleTimeString('zh-CN', { hour12: false })
}

function formatTime(ms) {
  if (!ms) return '—'
  return new Date(ms).toLocaleTimeString('zh-CN', { hour12: false })
}

function formatDateTime(ms) {
  if (!ms) return '—'
  return new Date(ms).toLocaleString('zh-CN', {
    hour12: false,
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (char) => {
    switch (char) {
      case '&':
        return '&amp;'
      case '<':
        return '&lt;'
      case '>':
        return '&gt;'
      case '"':
        return '&quot;'
      default:
        return '&#39;'
    }
  })
}

function buildMarkerIcon(device) {
  const airport = isDock(device)
  const kind = airport ? 'airport' : 'drone'
  const state = device.online ? 'online' : 'offline'
  return L.divIcon({
    className: 'device-marker-wrap',
    html: `<div class="device-marker device-marker--${kind} is-${state}">
        <span class="marker-pulse"></span>
        <span class="marker-body">${airport ? AIRPORT_GLYPH : DRONE_GLYPH}</span>
      </div>`,
    iconSize: airport ? [46, 46] : [30, 30],
    iconAnchor: airport ? [23, 23] : [15, 15]
  })
}

function buildTooltip(device) {
  return `<span class="device-tooltip-name">${escapeHtml(device.name)}</span>
    <span class="device-tooltip-state is-${device.online ? 'online' : 'offline'}">${device.online ? '在线' : '离线'}</span>`
}

function buildPopup(device) {
  const parent = device.parentName
    ? `<span class="popup-parent">归属 ${escapeHtml(device.parentName)}</span>`
    : ''
  const rows = [
    `<div class="popup-row"><span>状态</span><strong class="is-${device.online ? 'online' : 'offline'}">${device.online ? '在线' : '离线'}</strong></div>`,
    `<div class="popup-row"><span>坐标</span><strong>${device.latitude.toFixed(5)}, ${device.longitude.toFixed(5)}</strong></div>`
  ]
  if (typeof device.height === 'number') {
    rows.push(`<div class="popup-row"><span>高度</span><strong>${device.height.toFixed(1)} m</strong></div>`)
  }
  if (device.locatedAt) {
    rows.push(`<div class="popup-row"><span>定位时间</span><strong>${formatTime(device.locatedAt)}</strong></div>`)
  }
  return `<div class="device-popup">
      <div class="popup-title">
        <span class="popup-led is-${device.online ? 'online' : 'offline'}"></span>
        <strong>${escapeHtml(device.name)}</strong>
        <em>${typeLabel(device)}</em>
      </div>
      <div class="popup-sub">${escapeHtml(device.modelName || '未知型号')} · ${escapeHtml(device.sn)}${parent}</div>
      <div class="popup-rows">${rows.join('')}</div>
    </div>`
}

function updateMapReadout() {
  if (!map) return
  const center = map.getCenter()
  mapCenter.value = { lat: center.lat, lng: center.lng }
  mapZoom.value = map.getZoom()
}

function initMap() {
  if (!mapEl.value || map) return
  map = L.map(mapEl.value, {
    center: [34.2, 108.9],
    zoom: 4,
    minZoom: 3,
    maxZoom: 19,
    worldCopyJump: true,
    zoomControl: false,
    attributionControl: true
  })
  L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', {
    maxZoom: 19,
    attribution: 'Imagery &copy; Esri'
  }).addTo(map)
  L.control.zoom({ position: 'bottomright' }).addTo(map)
  L.control.scale({ imperial: false, position: 'bottomleft', maxWidth: 120 }).addTo(map)
  markerLayer = L.layerGroup().addTo(map)
  map.on('moveend zoomend', updateMapReadout)
  updateMapReadout()
  window.requestAnimationFrame(() => {
    if (map) map.invalidateSize()
  })
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      if (map) map.invalidateSize()
    })
    resizeObserver.observe(mapEl.value)
  }
}

function syncMarkers() {
  if (!map || !markerLayer) return
  const seen = new Set()
  const positioned = devicesWithPosition.value

  for (const device of positioned) {
    seen.add(device.sn)
    const latlng = [device.latitude, device.longitude]
    let marker = markers.get(device.sn)
    const iconKey = `${device.online ? 'online' : 'offline'}|${device.deviceClass}|${device.name}`
    const icon = buildMarkerIcon(device)

    if (!marker) {
      marker = L.marker(latlng, {
        icon,
        title: device.name,
        keyboard: false,
        riseOnHover: true,
        zIndexOffset: isDock(device) ? 200 : 300
      })
      marker.bindPopup(buildPopup(device), {
        className: 'device-popup-shell',
        closeButton: false,
        offset: [0, -4],
        maxWidth: 320
      })
      marker.bindTooltip(buildTooltip(device), {
        direction: 'top',
        offset: [0, isDock(device) ? -26 : -18],
        className: 'device-tooltip',
        opacity: 1
      })
      marker.on('click', () => {
        focusedSn.value = device.sn
      })
      marker.addTo(markerLayer)
      marker.__iconKey = iconKey
      markers.set(device.sn, marker)
    } else {
      marker.setLatLng(latlng)
      if (marker.__iconKey !== iconKey) {
        marker.setIcon(icon)
        marker.__iconKey = iconKey
      }
      marker.setPopupContent(buildPopup(device))
      marker.setTooltipContent(buildTooltip(device))
    }
  }

  for (const [sn, marker] of markers) {
    if (!seen.has(sn)) {
      markerLayer.removeLayer(marker)
      markers.delete(sn)
    }
  }

  if (!hasAutoFit && positioned.length) {
    const bounds = L.latLngBounds(positioned.map((device) => [device.latitude, device.longitude]))
    if (bounds.isValid()) {
      map.fitBounds(bounds, { padding: [70, 70], maxZoom: 15, animate: false })
      hasAutoFit = true
      updateMapReadout()
    }
  }
}

function focusDevice(device) {
  if (!map || !hasPosition(device)) return
  const marker = markers.get(device.sn)
  if (!marker) return
  focusedSn.value = device.sn
  map.flyTo([device.latitude, device.longitude], Math.max(map.getZoom(), 15), { duration: 0.65 })
  marker.openPopup()
}

function toggleAutoRefresh() {
  autoRefresh.value = !autoRefresh.value
  if (autoRefresh.value) {
    load()
  } else {
    window.clearTimeout(pollTimer)
    pollTimer = null
  }
}

function handleVisibilityChange() {
  if (document.hidden) {
    window.clearTimeout(pollTimer)
    pollTimer = null
  } else if (alive && autoRefresh.value) {
    load()
  }
}

function scheduleNext() {
  window.clearTimeout(pollTimer)
  if (!alive || !autoRefresh.value || document.hidden) return
  const interval = Math.max(5000, Number(overview.value.refreshIntervalMs) || 10000)
  pollTimer = window.setTimeout(load, interval)
}

async function load() {
  if (refreshing.value) return
  refreshing.value = true
  try {
    const data = await fetchDashboardOverview()
    if (!alive) return
    overview.value = data
    refreshError.value = ''
    await nextTick()
    syncMarkers()
  } catch (error) {
    if (!alive) return
    refreshError.value =
      error && error.name === 'AbortError'
        ? '请求超时，未能在 8 秒内读取看板接口。'
        : `看板接口请求失败：${error && error.message ? error.message : '网络异常'}`
  } finally {
    if (alive) {
      refreshing.value = false
      scheduleNext()
    }
  }
}

onMounted(() => {
  initMap()
  load()
  clockTimer = window.setInterval(() => {
    clock.value = formatClock()
  }, 1000)
  document.addEventListener('visibilitychange', handleVisibilityChange)
})

onBeforeUnmount(() => {
  alive = false
  window.clearTimeout(pollTimer)
  window.clearInterval(clockTimer)
  clockTimer = null
  document.removeEventListener('visibilitychange', handleVisibilityChange)
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  if (map) {
    map.remove()
    map = null
  }
  markers = new Map()
  markerLayer = null
})
</script>
