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
        <span class="toolbar-status" :class="{ warn: statusTone === 'warn' }">{{ statusText }}</span>
        <button type="button" class="toolbar-btn" @click="reload">重新加载</button>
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
  statusText.value = '正在装载驾驶舱…'
  statusTone.value = 'ok'
}

function handleMessage(event) {
  if (event.origin !== window.location.origin) return
  const data = event.data
  if (!data || data.source !== 'skyfalcon-cockpit') return
  if (data.type === 'ready') {
    statusText.value = '驾驶舱在线'
    statusTone.value = 'ok'
    panelHint.value = ''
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
