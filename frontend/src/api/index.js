export const FALLBACK_PLATFORM = {
  name: '云隼 SkyFalcon 无人机管理平台',
  shortName: '云隼 SkyFalcon',
  nameEn: 'SkyFalcon Drone Operations Platform',
  slogan: '让每一次起飞都有迹可循'
}

export const FALLBACK_USER = {
  account: 'paas_test',
  displayName: '演示账号',
  role: '平台管理员'
}

async function getJson(url, timeout = 4000) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeout)
  try {
    const response = await fetch(url, {
      signal: controller.signal,
      headers: { Accept: 'application/json' }
    })
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`)
    }
    return await response.json()
  } finally {
    clearTimeout(timer)
  }
}

export async function fetchPlatformInfo() {
  try {
    return await getJson('/api/platform/info')
  } catch {
    return { ...FALLBACK_PLATFORM }
  }
}

export async function fetchCurrentUser() {
  try {
    return await getJson('/api/auth/me')
  } catch {
    return { ...FALLBACK_USER }
  }
}

/**
 * 数据看板真实数据。失败时直接抛错，由页面展示错误状态，绝不回退到演示数据。
 */
export async function fetchDashboardOverview() {
  return await getJson('/api/dashboard/overview', 8000)
}

/* ── 设备管理 ─────────────────────────────────────────── */

export async function fetchDeviceTree() {
  return await getJson('/api/devices/tree', 8000)
}

export async function fetchDevices() {
  return await getJson('/api/devices', 8000)
}

export async function fetchDeviceDetail(sn) {
  return await getJson(`/api/devices/${encodeURIComponent(sn)}`, 12000)
}

export async function fetchDeviceOsd(sn) {
  return await getJson(`/api/devices/${encodeURIComponent(sn)}/osd`, 8000)
}

export async function fetchDeviceOsdChanges(sn, since = 0, limit = 200) {
  return await getJson(
    `/api/devices/${encodeURIComponent(sn)}/osd/changes?since=${since}&limit=${limit}`,
    8000
  )
}

export async function fetchDockSnapshots() {
  return await getJson('/api/devices/snapshots/docks', 20000)
}

export async function fetchDroneSnapshots() {
  return await getJson('/api/devices/snapshots/drones', 20000)
}

export const DEVICE_EVENT_STREAM_URL = '/api/devices/stream'

/* ── 航线库 ───────────────────────────────────────────── */

async function sendJson(url, method, body, timeout = 20000) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeout)
  try {
    const response = await fetch(url, {
      method,
      signal: controller.signal,
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/json'
      },
      body: body === undefined ? undefined : JSON.stringify(body)
    })
    const text = await response.text()
    const payload = text ? JSON.parse(text) : null
    if (!response.ok) {
      const message = (payload && payload.error) || `HTTP ${response.status}`
      throw new Error(message)
    }
    return payload
  } catch (error) {
    if (error.name === 'AbortError') {
      throw new Error('请求超时')
    }
    throw error
  } finally {
    clearTimeout(timer)
  }
}

export async function fetchWaylines(page = 1, pageSize = 20) {
  return await getJson(`/api/waylines?page=${page}&pageSize=${pageSize}`, 20000)
}

export async function fetchWaylineDetail(uuid) {
  return await getJson(`/api/waylines/${encodeURIComponent(uuid)}`, 20000)
}

export async function renameWayline(uuid, name) {
  return await sendJson(`/api/waylines/${encodeURIComponent(uuid)}`, 'PUT', { name })
}

export async function deleteWaylines(uuids) {
  return await sendJson('/api/waylines', 'DELETE', { uuids })
}

/* ── 任务管理 ─────────────────────────────────────────── */

export async function fetchTasks(page = 1, pageSize = 20, status = null, name = '') {
  const params = new URLSearchParams({ page: String(page), pageSize: String(pageSize) })
  if (status !== null && status !== '' && status !== undefined) {
    params.set('status', String(status))
  }
  if (name) params.set('name', name)
  return await getJson(`/api/tasks?${params.toString()}`, 20000)
}

export async function fetchTaskDetail(uuid) {
  return await getJson(`/api/tasks/${encodeURIComponent(uuid)}`, 20000)
}

export async function createTask(payload) {
  return await sendJson('/api/tasks', 'POST', payload)
}

export async function pauseTask(uuid) {
  return await sendJson(`/api/tasks/${encodeURIComponent(uuid)}/pause`, 'POST', {})
}

export async function resumeTask(uuid) {
  return await sendJson(`/api/tasks/${encodeURIComponent(uuid)}/resume`, 'POST', {})
}

export async function deleteTask(uuid) {
  return await sendJson(`/api/tasks/${encodeURIComponent(uuid)}`, 'DELETE', undefined)
}

/* ── SEI 与 OSD ───────────────────────────────────────── */

export async function fetchSeiStatus() {
  return await getJson('/api/sei/status', 8000)
}

export async function startSei(droneSn) {
  return await sendJson('/api/sei/start', 'POST', { droneSn }, 45000)
}

export async function stopSei() {
  return await sendJson('/api/sei/stop', 'POST', {}, 15000)
}

export async function fetchSeiOsd(droneSn) {
  return await getJson(`/api/sei/osd?droneSn=${encodeURIComponent(droneSn)}`, 8000)
}

/* ── AI Agent（MCP 规划与执行）─────────────────────────── */

export async function planAgent(message) {
  return await sendJson('/api/agent/plan', 'POST', { message }, 180000)
}

export async function executeAgent(planId, approvedStepIds, highRiskApprovals) {
  return await sendJson(
    '/api/agent/execute',
    'POST',
    { planId, approvedStepIds, highRiskApprovals },
    30000
  )
}

export async function cancelAgent(planId) {
  return await sendJson('/api/agent/cancel', 'POST', { planId }, 15000)
}

export async function fetchAgentPlan(planId) {
  return await getJson(`/api/agent/plan/${encodeURIComponent(planId)}`, 8000)
}

/* ── 媒体库（SDK MediaServiceModule）──────────────────── */

export async function fetchMedia({
  deviceSn = '',
  type = 'all',
  cursor = 0,
  pageSize = 24
} = {}) {
  const params = new URLSearchParams({
    type: type || 'all',
    cursor: String(cursor),
    pageSize: String(pageSize)
  })
  if (deviceSn) params.set('deviceSn', deviceSn)
  return await getJson(`/api/media?${params.toString()}`, 25000)
}

export async function fetchMediaDownloadUrl(fileId) {
  return await getJson(`/api/media/${encodeURIComponent(fileId)}/download-url`, 25000)
}

export async function fetchMediaDownloadUrls(objectKeys) {
  return await sendJson('/api/media/download-urls', 'POST', { objectKeys }, 25000)
}

export async function deleteMediaFiles(fileIds) {
  return await sendJson('/api/media', 'DELETE', { fileIds, confirm: true }, 30000)
}
