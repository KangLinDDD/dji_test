<template>
  <section class="module-view sei-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">TELEMETRY STREAM</span>
        <h1>SEI 与 OSD</h1>
        <p>
          开启直播链路后订阅 ArSeiInfo 与 FovSeiInfo，帧级姿态经 WebSocket 推送至浏览器；
          右侧 Cesium 绘制飞机、相机三轴、视锥与贴地四边形，并以 OSD 字段变更速率作为频率对照。
          若底座直播未被 SDK 识别为 RTC 通道，后端会按 OSD 派生「模拟 SEI」，页面会以黄色标记明确提示。
        </p>
      </div>
      <div class="sei-header-tools">
        <span class="link-badge" :class="{ warn: Boolean(error) || seiUnavailable || simulated, on: active && !seiUnavailable && !simulated }">
          <span class="link-dot" aria-hidden="true"></span>
          {{ error ? 'LINK FAULT' : active ? (simulated ? '模拟 SEI' : seiUnavailable ? 'SEI 不可用' : 'SEI LIVE') : 'SEI STANDBY' }}
        </span>
        <button class="ghost-btn" type="button" :disabled="loadingDevices" @click="reload">
          <span aria-hidden="true">↻</span>
          {{ loadingDevices ? '读取中…' : '刷新设备' }}
        </button>
      </div>
    </header>

    <p v-if="error" class="console-alert" role="alert">
      <strong>SEI 链路异常</strong>
      <span>{{ error }}</span>
      <button type="button" class="ghost-btn" @click="refreshStatus">重试</button>
    </p>

    <section class="console-panel sei-console" aria-label="SEI 链路控制">
      <div class="tactical-head">
        <div class="tactical-title">
          <span class="rail-tag">LIVE LINK</span>
          <h2>直播与订阅</h2>
        </div>
        <div class="tactical-meta">
          <span class="live-chip" :class="{ 'is-stale': !active, 'is-pending': starting }">
            <i></i>
            {{ starting ? 'CONNECTING' : active ? 'STREAMING' : 'IDLE' }}
          </span>
          <span v-if="active" class="tactical-chip">PAYLOAD {{ status?.payloadIndex ?? '—' }}</span>
          <span v-if="active" class="tactical-chip">CLIENTS {{ status?.subscribers ?? 0 }}</span>
        </div>
      </div>

      <div class="sei-controls">
        <label class="device-field">
          <span>执行飞机</span>
          <select v-model="selectedSn" :disabled="active || starting">
            <option value="" disabled>选择在线飞机</option>
            <option v-for="drone in drones" :key="drone.sn" :value="drone.sn">
              {{ drone.name || drone.sn }} · {{ drone.online ? '在线' : '离线' }} · {{ drone.sn }}
            </option>
          </select>
        </label>

        <div class="device-facts" v-if="selectedDrone">
          <span class="fact"><b>型号</b>{{ selectedDrone.modelName || '—' }}</span>
          <span class="fact"><b>所属机场</b>{{ dockName || selectedDrone.parentSn || '—' }}</span>
          <span class="fact" :class="{ offline: !selectedDrone.online }">
            <b>状态</b>{{ selectedDrone.online ? '在线' : '离线' }}
          </span>
        </div>

        <div class="sei-actions">
          <button
            class="primary-btn"
            type="button"
            :disabled="!canStart"
            @click="start"
          >
            <span aria-hidden="true">▶</span>
            {{ starting ? '建立直播链路…' : '开启 SEI 链路' }}
          </button>
          <button
            class="ghost-btn danger"
            type="button"
            :disabled="!active || stopping"
            @click="stop"
          >
            <span aria-hidden="true">■</span>
            {{ stopping ? '停止中…' : '停止链路' }}
          </button>
        </div>
      </div>

      <p v-if="starting" class="sei-progress" role="status">
        <span class="pulse" aria-hidden="true"></span>
        正在查询可用直播负载并启动 WebRTC 直播，最长约 30 秒，请保持页面开启。
      </p>
      <p v-else-if="active" class="sei-progress success" role="status">
        链路已建立：{{ activeDrone }} · 开始于 {{ startedLabel }}。OSD 遥测持续推送到下方地图，SEI 帧状态见下方提示。
      </p>
      <p v-else class="sei-progress">
        未开启直播时无法订阅 SEI。选择一架在线飞机并开启链路，页面将自动订阅 AR / FOV 两路 SEI 并开始推送 OSD。
      </p>
      <p v-if="simulated" class="sei-progress warn" role="status">
        <strong>当前为模拟 SEI（非真实链路）。</strong>
        {{ status?.simulationReason || '底座直播类型不被当前 SDK 识别，无法建立 RTC 通道，收不到 ArSeiInfo / FovSeiInfo。' }}
        页面中的相机三轴、视锥与位置由 OSD 遥测（经纬高 + 云台/飞机姿态）以 ~30Hz 派生，
        仅用于演示，不代表真实 SEI 帧；OSD 数据本身来自设备上报。
      </p>
      <p v-else-if="seiUnavailable" class="sei-progress warn" role="status">
        直播已建立，但底座返回的 <code>url_type=srs</code> 不被当前 SDK 识别：SDK 3.3.5 只把
        <code>url_type=drtc</code>（provider 2）或 <code>url_type=agora</code> 且
        <code>provider_url</code> 含 <code>whep</code>（provider 5）映射为可用通道，
        <code>srs</code> 会解析成 <code>provider_type=0</code>，<code>AddChannel</code> 直接报
        <code>channel is null</code>。失败发生在建立通道阶段，与媒体服务器上有没有视频流无关，
        外部推流也无法绕过；需让底座返回 SDK 支持的直播类型（推荐 <code>drtc</code>）。
        OSD 遥测仍按 ~0.5Hz 推送，地图上的飞机与机场位置来自 OSD。
      </p>
    </section>

    <section v-if="active" class="sei-stage" aria-label="SEI 三维可视化">
      <iframe
        :key="frameKey"
        :src="frameSrc"
        class="sei-frame"
        title="SEI 与 OSD 三维可视化"
        allow="autoplay; fullscreen"
      ></iframe>
      <button class="float-stop" type="button" :disabled="stopping" @click="stop">
        ■ 停止 SEI
      </button>
      <div class="stage-tag">
        <span>AR {{ simulated ? '模拟 ~30Hz' : `${arHint}` }}</span>
        <span>FOV 帧级</span>
        <span>OSD ~0.5Hz</span>
      </div>
    </section>

    <section v-else class="sei-idle-grid">
      <article class="channel-card">
        <span class="channel-code">SEI · AR</span>
        <h3>ArSeiInfo</h3>
        <p>帧级相机姿态（yaw / pitch / roll）、相对机场的北东偏移与高度。速率随视频帧率，通常 25–30Hz。</p>
        <dl>
          <div><dt>单位</dt><dd>度 / 毫米</dd></div>
          <div><dt>来源</dt><dd>WebRTC 直播码流</dd></div>
        </dl>
      </article>
      <article class="channel-card">
        <span class="channel-code">SEI · FOV</span>
        <h3>FovSeiInfo</h3>
        <p>靶面尺寸与当前焦距，经针孔模型换算水平/垂直视场角，驱动视锥与贴地四边形的张角。</p>
        <dl>
          <div><dt>单位</dt><dd>微米 → 度</dd></div>
          <div><dt>来源</dt><dd>WebRTC 直播码流</dd></div>
        </dl>
      </article>
      <article class="channel-card accent">
        <span class="channel-code">OSD</span>
        <h3>设备遥测</h3>
        <p>飞机与机场的慢通道遥测，设备侧固定约 0.5Hz，不可调。页面以字段变更速率与 SEI 帧率做对照。</p>
        <dl>
          <div><dt>单位</dt><dd>字段 / 秒</dd></div>
          <div><dt>来源</dt><dd>设备 WebSocket</dd></div>
        </dl>
      </article>
    </section>

    <section v-if="!active" class="sei-preview console-panel">
      <div class="tactical-head">
        <div class="tactical-title">
          <span class="rail-tag">VISUALIZATION</span>
          <h2>开启后的地图视角</h2>
        </div>
      </div>
      <ul class="preview-list">
        <li><i class="sw sw-aircraft" aria-hidden="true"></i>飞机模型：按 OSD 航向与位置程序化绘制，无 glTF 依赖</li>
        <li><i class="sw sw-optical" aria-hidden="true"></i>相机三轴：红=光轴，另两轴对应相机 X / Y</li>
        <li><i class="sw sw-frustum" aria-hidden="true"></i>视锥线框：由 SEI 姿态与 FOV 角实时驱动</li>
        <li><i class="sw sw-footprint" aria-hidden="true"></i>贴地四边形：远平面四角射线与椭球面求交</li>
        <li><i class="sw sw-osd" aria-hidden="true"></i>OSD 对照：飞机与机场字段流与变更频率</li>
      </ul>
    </section>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  fetchDevices,
  fetchSeiStatus,
  startSei,
  stopSei
} from '../api'

const devices = ref([])
const loadingDevices = ref(false)
const starting = ref(false)
const stopping = ref(false)
const error = ref('')
const status = ref(null)
const selectedSn = ref('')
const activeDrone = ref('')
const frameKey = ref(0)

const drones = computed(() =>
  devices.value.filter((item) => item.deviceClass === 'drone')
)

const selectedDrone = computed(() =>
  drones.value.find((item) => item.sn === selectedSn.value) || null
)

const dockName = computed(() => {
  const parentSn = selectedDrone.value?.parentSn
  if (!parentSn) return ''
  const dock = devices.value.find((item) => item.sn === parentSn)
  return dock?.name || parentSn
})

const active = computed(() => Boolean(status.value?.active))
// 后端在 RTC 通道不可用时按 OSD 派生模拟 SEI，页面必须明确标注，避免与真实 SEI 混淆
const simulated = computed(() => Boolean(active.value && status.value?.simulated))
// 底座为 SRS(provider_type=0) 时直播能起，但 SDK 建立不了 RTC 通道，SEI 帧始终为 0
const seiUnavailable = computed(() => {
  if (!active.value || simulated.value || status.value?.arFrames !== 0) return false
  const startedAt = Number(status.value?.startedAt || 0)
  // 给直播建立和首帧 SEI 留 8 秒余量，避免刚开启就误报
  return startedAt > 0 && Date.now() - startedAt > 8000
})
const canStart = computed(() => Boolean(selectedSn.value) && !active.value && !starting.value)
const frameSrc = computed(
  () => `/sei-osd.html?droneSn=${encodeURIComponent(activeDrone.value || selectedSn.value)}`
)
const startedLabel = computed(() => {
  const startedAt = status.value?.startedAt
  if (!startedAt) return '—'
  return new Date(startedAt).toLocaleTimeString('zh-CN', { hour12: false })
})
const arHint = computed(() => '帧级')

let statusTimer = null

async function loadDevices() {
  loadingDevices.value = true
  try {
    devices.value = (await fetchDevices()) || []
    if (!selectedSn.value && drones.value.length) {
      const preferred = drones.value.find((item) => item.online) || drones.value[0]
      selectedSn.value = preferred.sn
    }
  } catch (loadError) {
    error.value = loadError.message || '设备列表读取失败'
  } finally {
    loadingDevices.value = false
  }
}

async function refreshStatus() {
  try {
    const next = await fetchSeiStatus()
    status.value = next
    if (next?.active && next.droneSn) {
      activeDrone.value = next.droneSn
      if (!selectedSn.value) selectedSn.value = next.droneSn
      error.value = next.error || ''
    } else {
      activeDrone.value = ''
    }
    if (!next?.active && !next?.error) {
      error.value = ''
    }
  } catch (statusError) {
    error.value = statusError.message || 'SEI 状态读取失败'
  }
}

async function reload() {
  await Promise.all([loadDevices(), refreshStatus()])
}

async function start() {
  if (!canStart.value) return
  error.value = ''
  starting.value = true
  try {
    const next = await startSei(selectedSn.value)
    status.value = next
    if (next?.active) {
      activeDrone.value = next.droneSn || selectedSn.value
      frameKey.value += 1
    } else {
      error.value = next?.error || '直播链路启动失败'
    }
  } catch (startError) {
    error.value = startError.message || 'SEI 链路启动失败'
    await refreshStatus().catch(() => {})
  } finally {
    starting.value = false
  }
}

async function stop() {
  if (stopping.value) return
  stopping.value = true
  try {
    const next = await stopSei()
    status.value = next
    activeDrone.value = ''
    error.value = next?.error || ''
  } catch (stopError) {
    error.value = stopError.message || '停止 SEI 失败'
  } finally {
    stopping.value = false
  }
}

function handleMessage(event) {
  const data = event.data
  if (!data || data.source !== 'skyfalcon-sei') return
  if (data.type === 'error') {
    error.value = data.message || '三维可视化页面异常'
  }
}

onMounted(async () => {
  await reload()
  statusTimer = setInterval(() => {
    if (document.visibilityState === 'visible' && !starting.value) {
      refreshStatus()
    }
  }, 8000)
  window.addEventListener('message', handleMessage)
})

onBeforeUnmount(() => {
  if (statusTimer) clearInterval(statusTimer)
  window.removeEventListener('message', handleMessage)
})
</script>

<style scoped>
.sei-view {
  min-width: 0;
}

.sei-header-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  justify-content: flex-end;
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
  letter-spacing: 0.14em;
  white-space: nowrap;
}

.link-badge.warn {
  border-color: rgba(245, 185, 66, 0.42);
  background: rgba(245, 185, 66, 0.1);
  color: var(--warn);
}

.link-badge.on {
  border-color: rgba(46, 230, 214, 0.5);
  box-shadow: 0 0 16px rgba(46, 230, 214, 0.18);
}

.link-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 8px currentColor;
}

.ghost-btn,
.primary-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px;
  border-radius: 8px;
  cursor: pointer;
  font-size: 12px;
  background: rgba(13, 23, 40, 0.7);
  border: 1px solid var(--border);
  color: var(--text-soft);
  transition: border-color 0.15s ease, color 0.15s ease, box-shadow 0.15s ease;
}

.ghost-btn:hover:not(:disabled) {
  border-color: var(--border-strong);
  color: var(--text);
}

.ghost-btn.danger:hover:not(:disabled) {
  border-color: rgba(255, 90, 90, 0.5);
  color: #ff9a9a;
}

.primary-btn {
  border-color: rgba(74, 168, 255, 0.5);
  background: linear-gradient(180deg, rgba(74, 168, 255, 0.24), rgba(74, 168, 255, 0.12));
  color: #d9ecff;
  font-weight: 600;
}

.primary-btn:hover:not(:disabled) {
  border-color: var(--accent);
  box-shadow: 0 0 18px rgba(74, 168, 255, 0.24);
}

.ghost-btn:disabled,
.primary-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.console-alert {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border: 1px solid rgba(245, 185, 66, 0.35);
  border-radius: 9px;
  background: rgba(245, 185, 66, 0.08);
  color: var(--warn);
  font-size: 12px;
}

.console-alert span {
  flex: 1;
  color: var(--text-soft);
}

.tactical-chip {
  padding: 4px 9px;
  border: 1px solid var(--border);
  border-radius: 999px;
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.1em;
  color: var(--muted);
}

.sei-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 16px 22px;
  padding: 14px 16px 6px;
}

.device-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 300px;
  flex: 1;
  max-width: 460px;
}

.device-field span {
  font-size: 11px;
  color: var(--muted);
}

.device-field select {
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: rgba(9, 17, 31, 0.9);
  color: var(--text);
  font-size: 12px;
}

.device-facts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  font-size: 11px;
  color: var(--muted);
}

.device-facts .fact {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}

.device-facts b {
  font-weight: 500;
  color: var(--muted);
  font-size: 10px;
}

.device-facts .fact.offline {
  color: var(--warn);
}

.sei-actions {
  display: flex;
  gap: 10px;
  margin-left: auto;
}

.sei-progress {
  margin: 6px 16px 14px;
  font-size: 11.5px;
  line-height: 1.65;
  color: var(--muted);
  display: flex;
  align-items: center;
  gap: 8px;
}

.sei-progress.success {
  color: var(--accent-2);
}

.sei-progress.warn {
  color: #f5c77a;
  align-items: flex-start;
}

.sei-progress.warn code {
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(245, 199, 122, 0.12);
  color: inherit;
}

.pulse {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 10px var(--accent);
  animation: seiPulse 1.1s ease-in-out infinite;
}

@keyframes seiPulse {
  0%,
  100% {
    opacity: 0.35;
    transform: scale(0.8);
  }
  50% {
    opacity: 1;
    transform: scale(1.1);
  }
}

.sei-stage {
  position: relative;
  height: min(74vh, 820px);
  min-height: 480px;
  border: 1px solid var(--border);
  border-radius: 12px;
  overflow: hidden;
  background: #060b16;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5);
}

.sei-frame {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
}

.float-stop {
  position: absolute;
  top: 14px;
  right: 14px;
  z-index: 5;
  padding: 8px 14px;
  border: 1px solid rgba(255, 90, 90, 0.45);
  border-radius: 999px;
  background: rgba(20, 8, 12, 0.82);
  color: #ff9a9a;
  font-size: 11.5px;
  cursor: pointer;
  backdrop-filter: blur(6px);
}

.float-stop:hover:not(:disabled) {
  border-color: #ff5a5a;
  box-shadow: 0 0 16px rgba(255, 90, 90, 0.3);
}

.float-stop:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.stage-tag {
  position: absolute;
  right: 16px;
  bottom: 16px;
  z-index: 5;
  display: flex;
  gap: 10px;
  padding: 7px 12px;
  border: 1px solid rgba(40, 58, 88, 0.7);
  border-radius: 999px;
  background: rgba(6, 11, 22, 0.8);
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.08em;
  pointer-events: none;
}

.sei-idle-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 14px;
}

.channel-card {
  padding: 16px 18px;
  border: 1px solid var(--border);
  border-radius: 11px;
  background: linear-gradient(180deg, rgba(11, 21, 38, 0.94), rgba(5, 10, 20, 0.96));
}

.channel-card.accent {
  border-color: rgba(245, 185, 66, 0.28);
}

.channel-code {
  font-family: var(--font-mono);
  font-size: 8.5px;
  letter-spacing: 0.2em;
  color: var(--accent-2);
}

.channel-card.accent .channel-code {
  color: var(--warn);
}

.channel-card h3 {
  margin: 7px 0 6px;
  font-size: 15px;
  font-weight: 600;
}

.channel-card p {
  margin: 0 0 12px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--muted);
}

.channel-card dl {
  display: flex;
  gap: 18px;
  margin: 0;
}

.channel-card dt {
  font-size: 9.5px;
  color: var(--muted);
}

.channel-card dd {
  margin: 2px 0 0;
  font-family: var(--font-mono);
  font-size: 10.5px;
  color: var(--text-soft);
}

.sei-preview {
  padding-bottom: 12px;
}

.preview-list {
  list-style: none;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 8px 20px;
  margin: 0;
  padding: 14px 18px 4px;
  font-size: 11.5px;
  color: var(--muted);
}

.preview-list li {
  display: flex;
  align-items: center;
  gap: 9px;
}

.sw {
  width: 12px;
  height: 3px;
  border-radius: 2px;
  flex-shrink: 0;
}

.sw-aircraft {
  background: #dbe9ff;
  box-shadow: 0 0 6px #dbe9ff;
}

.sw-optical {
  background: #ff6b6b;
  box-shadow: 0 0 6px #ff6b6b;
}

.sw-frustum {
  background: #4aa8ff;
  box-shadow: 0 0 6px #4aa8ff;
}

.sw-footprint {
  background: #f5b942;
  box-shadow: 0 0 6px #f5b942;
}

.sw-osd {
  background: #2ee6d6;
  box-shadow: 0 0 6px #2ee6d6;
}

@media (max-width: 860px) {
  .sei-controls {
    flex-direction: column;
    align-items: stretch;
  }

  .device-field {
    max-width: none;
  }

  .sei-actions {
    margin-left: 0;
  }

  .sei-stage {
    height: 68vh;
    min-height: 380px;
  }
}
</style>
