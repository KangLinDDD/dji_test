<template>
  <section class="cockpit-stage" aria-label="驾驶舱">
    <div class="cockpit-frame">
      <iframe
        v-if="iframeSrc"
        :key="iframeKey"
        :src="iframeSrc"
        class="cockpit-iframe"
        title="FlightHub 驾驶舱"
        allow="autoplay; fullscreen; microphone; camera; clipboard-write"
        @load="onFrameLoad"
      ></iframe>
      <div v-else class="cockpit-empty">
        <div class="empty-spinner" aria-hidden="true"></div>
        <p>{{ loadError || '正在获取机场与飞机列表…' }}</p>
        <button v-if="loadError" type="button" class="toolbar-btn" @click="loadDevices">重试</button>
      </div>
    </div>

    <div class="cockpit-toolbar" role="toolbar" aria-label="驾驶舱设备选择">
      <div class="toolbar-brand">
        <span class="brand-dot" aria-hidden="true"></span>
        <div class="brand-copy">
          <strong>实时驾驶舱</strong>
          <span>LIVE COCKPIT · FH2</span>
        </div>
      </div>

      <label class="toolbar-field">
        <span>机场</span>
        <select v-model="gatewaySn" @change="onGatewayChange">
          <option value="" disabled>选择机场</option>
          <option v-for="dock in dockOptions" :key="dock.sn" :value="dock.sn">
            {{ dock.name || dock.sn }}{{ dock.online ? '' : '（离线）' }}
          </option>
        </select>
      </label>

      <label class="toolbar-field">
        <span>飞机</span>
        <select v-model="droneSn">
          <option value="">（无机型/未挂载）</option>
          <option v-for="drone in droneOptions" :key="drone.sn" :value="drone.sn">
            {{ drone.name || drone.sn }}{{ drone.online ? '' : '（离线）' }}
          </option>
        </select>
      </label>

      <div class="toolbar-actions">
        <span class="toolbar-status" :class="statusTone">{{ statusText }}</span>
        <button type="button" class="toolbar-btn" :disabled="!iframeSrc" @click="openStandalone">
          独立打开
        </button>
        <button type="button" class="toolbar-btn" @click="reload">重新加载</button>
      </div>
    </div>

    <div v-if="errorInfo" class="cockpit-error" role="alert">
      <div class="error-head">
        <strong>{{ errorInfo.title }}</strong>
        <button type="button" class="error-close" aria-label="关闭提示" @click="errorInfo = null">×</button>
      </div>
      <p class="error-detail">{{ errorInfo.detail }}</p>
      <pre v-if="errorInfo.log" class="error-log">{{ errorInfo.log }}</pre>
      <div class="error-actions">
        <button type="button" class="toolbar-btn" @click="reload">重新加载</button>
        <button type="button" class="toolbar-btn" @click="openStandalone">新窗口打开</button>
      </div>
    </div>

    <div class="cockpit-hint" v-if="panelHint">
      <span aria-hidden="true">◈</span>
      {{ panelHint }}
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { fetchDevices } from '../api'

const STORAGE_KEY = 'skyfalcon.cockpit.selection'

const devices = ref([])
const gatewaySn = ref('')
const droneSn = ref('')
const iframeKey = ref(0)
const loadError = ref('')
const statusText = ref('准备就绪')
const statusTone = ref('ok')
const panelHint = ref('')
const errorInfo = ref(null)
const cockpitReady = ref(false)

const dockOptions = computed(() =>
  devices.value
    .filter((device) => device.deviceClass !== 'drone')
    .sort((a, b) => Number(b.online) - Number(a.online))
)

const droneOptions = computed(() =>
  devices.value.filter(
    (device) => device.deviceClass === 'drone' && (!gatewaySn.value || device.parentSn === gatewaySn.value)
  )
)

const iframeSrc = computed(() => {
  if (!gatewaySn.value) return ''
  const params = new URLSearchParams()
  params.set('gatewaySn', gatewaySn.value)
  if (droneSn.value) params.set('droneSn', droneSn.value)
  return `/cockpit.html?${params.toString()}`
})

function onGatewayChange() {
  const firstDrone = devices.value.find(
    (device) => device.deviceClass === 'drone' && device.parentSn === gatewaySn.value
  )
  droneSn.value = firstDrone ? firstDrone.sn : ''
  persistSelection()
  statusText.value = '设备已切换'
  statusTone.value = 'ok'
  reload()
}

function persistSelection() {
  try {
    localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({ gatewaySn: gatewaySn.value, droneSn: droneSn.value })
    )
  } catch {
    /* localStorage 不可用时忽略 */
  }
}

function restoreSelection() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return null
    return JSON.parse(raw)
  } catch {
    return null
  }
}

function reload() {
  iframeKey.value += 1
  errorInfo.value = null
  panelHint.value = ''
  cockpitReady.value = false
  statusText.value = '正在装载驾驶舱…'
  statusTone.value = 'ok'
}

function openStandalone() {
  if (!iframeSrc.value) return
  window.open(iframeSrc.value, '_blank', 'noopener')
}

function onFrameLoad(event) {
  // 仅代表 cockpit.html 静态页加载完成，FH2 与微应用仍在初始化
  if (cockpitReady.value) return
  const win = event.target && event.target.contentWindow
  if (!win) return
  try {
    // 同源时能读到地址；抛出说明 iframe 被微应用整页跳转到了 FH2 站点（Q6 闪退）
    win.location.href
  } catch {
    statusText.value = '驾驶舱被重定向'
    statusTone.value = 'error'
    errorInfo.value = {
      title: '驾驶舱被重定向到外部页面',
      detail:
        'FlightHub 微应用触发了整页跳转，iframe 已离开驾驶舱。请点击“新窗口打开”在新标签页加载，或刷新页面重试。',
      log: ''
    }
    return
  }
  if (statusTone.value === 'error') return
  statusText.value = '页面已加载，正在初始化 FH2…'
  statusTone.value = 'warn'
}

function handleMessage(event) {
  if (event.origin !== window.location.origin) return
  const data = event.data
  if (!data || data.source !== 'skyfalcon-cockpit') return
  if (data.type === 'ready') {
    cockpitReady.value = true
    statusText.value = '驾驶舱在线'
    statusTone.value = 'ok'
    errorInfo.value = null
    panelHint.value = ''
  } else if (data.type === 'loading') {
    cockpitReady.value = false
    statusText.value = '正在初始化 FlightHub 驾驶舱…'
    statusTone.value = 'warn'
    errorInfo.value = null
  } else if (data.type === 'warning') {
    statusText.value = '已渲染（告警）'
    statusTone.value = 'warn'
    errorInfo.value = {
      title: data.title || '驾驶舱告警',
      detail: data.detail || '驾驶舱未返回具体原因，请查看下方提示。',
      log: data.log || ''
    }
  } else if (data.type === 'error' || data.type === 'timeout') {
    statusText.value = '驾驶舱异常'
    statusTone.value = 'error'
    errorInfo.value = {
      title: data.title || (data.type === 'timeout' ? '驾驶舱加载超时' : '驾驶舱加载失败'),
      detail: data.detail || '驾驶舱未能完成初始化，可尝试重新加载或在新窗口打开。',
      log: data.log || ''
    }
  } else if (data.type === 'panel-open') {
    panelHint.value = `扩展面板已打开：${data.panel === 'brief' ? '机队实时简报' : '机场与飞机遥测'}`
  } else if (data.type === 'panel-close') {
    panelHint.value = ''
  }
}

async function loadDevices() {
  loadError.value = ''
  try {
    const list = await fetchDevices()
    devices.value = Array.isArray(list) ? list : []
    if (!devices.value.length) {
      loadError.value = '平台尚未返回任何机场，请确认设备已上线。'
      return
    }
    const saved = restoreSelection()
    const available = new Set(devices.value.map((device) => device.sn))
    let nextGateway = saved && available.has(saved.gatewaySn) ? saved.gatewaySn : ''
    if (!nextGateway) {
      const onlineDock = devices.value.find(
        (device) => device.deviceClass !== 'drone' && device.online
      )
      nextGateway = (onlineDock || dockOptions.value[0] || {}).sn || ''
    }
    gatewaySn.value = nextGateway

    const dronesOfGateway = devices.value.filter(
      (device) => device.deviceClass === 'drone' && device.parentSn === nextGateway
    )
    let nextDrone = saved && dronesOfGateway.some((d) => d.sn === saved.droneSn) ? saved.droneSn : ''
    if (!nextDrone && dronesOfGateway.length) {
      const onlineDrone = dronesOfGateway.find((device) => device.online)
      nextDrone = (onlineDrone || dronesOfGateway[0]).sn
    }
    droneSn.value = nextDrone
    persistSelection()
    statusText.value = gatewaySn.value ? '准备就绪' : '未找到可用机场'
  } catch (error) {
    loadError.value = `获取设备列表失败：${error.message}`
  }
}

onMounted(() => {
  window.addEventListener('message', handleMessage)
  loadDevices()
})

onBeforeUnmount(() => {
  window.removeEventListener('message', handleMessage)
})
</script>

<style scoped>
.cockpit-stage {
  position: fixed;
  inset: var(--topbar-h) 0 0 0;
  z-index: 5;
  background: #060b16;
  overflow: hidden;
}

.cockpit-frame {
  position: absolute;
  inset: 0;
}

.cockpit-iframe {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
  background: #060b16;
}

.cockpit-empty {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 16px;
  color: var(--muted);
  font-size: 13px;
}

.empty-spinner {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  border: 3px solid rgba(74, 168, 255, 0.16);
  border-top-color: var(--accent);
  animation: cockpit-spin 0.9s linear infinite;
}

@keyframes cockpit-spin {
  to {
    transform: rotate(360deg);
  }
}

.cockpit-toolbar {
  position: absolute;
  top: 14px;
  left: 16px;
  z-index: 30;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  max-width: calc(100vw - 48px);
  padding: 9px 14px;
  border: 1px solid rgba(74, 168, 255, 0.26);
  border-radius: 12px;
  background: rgba(6, 11, 22, 0.86);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.5);
  backdrop-filter: blur(10px);
}

.toolbar-brand {
  display: flex;
  align-items: center;
  gap: 9px;
  padding-right: 12px;
  border-right: 1px solid rgba(74, 168, 255, 0.18);
}

.brand-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--accent-2);
  box-shadow: 0 0 10px rgba(46, 230, 214, 0.8);
}

.brand-copy {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}

.brand-copy strong {
  font-size: 12px;
  letter-spacing: 1px;
  color: var(--text);
}

.brand-copy span {
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 2px;
  color: var(--accent-2);
}

.toolbar-field {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  color: var(--muted);
}

.toolbar-field select {
  min-width: 170px;
  padding: 6px 10px;
  border: 1px solid rgba(74, 168, 255, 0.26);
  border-radius: 8px;
  background: rgba(9, 17, 31, 0.95);
  color: var(--text);
  font-size: 12px;
  outline: none;
}

.toolbar-field select:focus-visible {
  border-color: var(--accent);
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  padding-left: 6px;
}

.toolbar-status {
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 1px;
  color: var(--accent-2);
}

.toolbar-status.warn {
  color: var(--warn);
}

.toolbar-status.error {
  color: #ff5a5a;
}

.toolbar-btn {
  padding: 6px 12px;
  border: 1px solid rgba(74, 168, 255, 0.32);
  border-radius: 8px;
  background: rgba(74, 168, 255, 0.1);
  color: var(--text);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.toolbar-btn:hover {
  border-color: var(--accent);
  background: rgba(74, 168, 255, 0.2);
}

.toolbar-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.cockpit-error {
  position: absolute;
  top: 74px;
  left: 16px;
  z-index: 31;
  width: min(560px, calc(100vw - 48px));
  padding: 14px 16px;
  border: 1px solid rgba(255, 90, 90, 0.45);
  border-radius: 12px;
  background: rgba(28, 8, 12, 0.94);
  box-shadow: 0 16px 40px rgba(0, 0, 0, 0.55);
  backdrop-filter: blur(10px);
  color: var(--text);
  font-size: 12px;
}

.error-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

.error-head strong {
  font-size: 13px;
  color: #ff8080;
}

.error-close {
  border: 0;
  background: transparent;
  color: var(--muted);
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
}

.error-detail {
  margin: 0 0 10px;
  line-height: 1.6;
  color: var(--text);
}

.error-log {
  max-height: 160px;
  margin: 0 0 10px;
  padding: 10px;
  overflow: auto;
  border: 1px solid rgba(255, 90, 90, 0.22);
  border-radius: 8px;
  background: rgba(0, 0, 0, 0.45);
  color: #ffb4b4;
  font-family: var(--font-mono);
  font-size: 10px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}

.error-actions {
  display: flex;
  gap: 10px;
}

.cockpit-hint {
  position: absolute;
  top: 74px;
  right: 22px;
  z-index: 30;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 12px;
  border: 1px solid rgba(46, 230, 214, 0.32);
  border-radius: 999px;
  background: rgba(6, 11, 22, 0.86);
  color: var(--accent-2);
  font-size: 11px;
  letter-spacing: 0.5px;
  backdrop-filter: blur(8px);
}

@media (max-width: 900px) {
  .cockpit-toolbar {
    right: 16px;
    gap: 8px;
  }

  .toolbar-field select {
    min-width: 128px;
  }
}
</style>
