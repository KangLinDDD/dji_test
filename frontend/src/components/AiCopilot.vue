<template>
  <div class="copilot">
    <Transition name="copilot-panel">
      <aside v-if="open" class="copilot-panel agent-panel" role="dialog" aria-label="AI Agent">
        <header class="copilot-head">
          <div class="copilot-title">
            <span class="copilot-orb" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none">
                <path
                  d="M12 3.2l1.9 5.4 5.4 1.9-5.4 1.9L12 17.8l-1.9-5.4-5.4-1.9 5.4-1.9L12 3.2Z"
                  fill="currentColor"
                />
                <path
                  d="M18.8 15.2l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8.8-2.2Z"
                  fill="currentColor"
                  opacity=".75"
                />
              </svg>
            </span>
            <div>
              <strong>AI Agent</strong>
              <p>MCP 工具规划 · 人工确认执行</p>
              <span class="agent-link" :class="{ online: wsState === 'online' }">
                {{ wsState === 'online' ? 'TOOL LINK ONLINE' : 'TOOL LINK RECONNECTING' }}
              </span>
            </div>
          </div>
          <button class="copilot-close" type="button" aria-label="关闭" @click="open = false">×</button>
        </header>

        <div ref="bodyRef" class="copilot-body agent-body" aria-live="polite">
          <div
            v-for="message in messages"
            :key="message.id"
            class="agent-msg"
            :class="message.role"
          >
            <template v-if="message.kind === 'plan' && message.state">
              <article class="agent-plan" :class="'plan-' + message.state.plan.status">
                <header class="agent-plan-head">
                  <div class="agent-plan-title">
                    <span class="agent-plan-kicker">EXECUTION PLAN</span>
                    <strong>{{ message.state.plan.summary }}</strong>
                  </div>
                  <span
                    class="agent-plan-status"
                    :class="'s-' + message.state.plan.status"
                    role="status"
                  >
                    {{ planStatusLabel(message.state.plan.status) }}
                  </span>
                </header>

                <p v-if="message.state.plan.answer" class="agent-answer">
                  {{ message.state.plan.answer }}
                </p>

                <p v-if="message.state.plan.status === 'awaiting_confirmation'" class="agent-validity">
                  计划编号 <code>{{ message.state.plan.planId }}</code> · 10 分钟内有效
                </p>

                <ol v-if="message.state.plan.steps.length" class="agent-steps">
                  <li
                    v-for="(step, index) in message.state.plan.steps"
                    :key="step.id"
                    class="agent-step"
                    :class="['risk-' + step.risk, 'is-' + stepStatus(message.state, step.id)]"
                  >
                    <div class="agent-step-head">
                      <span class="agent-step-index" aria-hidden="true">{{ index + 1 }}</span>
                      <div class="agent-step-name">
                        <strong>{{ step.title }}</strong>
                        <code>{{ step.tool }}</code>
                      </div>
                      <span class="agent-risk-badge" :class="'risk-' + step.risk">
                        {{ riskLabel(step.risk) }}
                      </span>
                      <span class="agent-step-state" :class="'is-' + stepStatus(message.state, step.id)">
                        {{ stepStatusLabel(stepStatus(message.state, step.id)) }}
                      </span>
                    </div>

                    <p v-if="step.reason" class="agent-step-reason">{{ step.reason }}</p>

                    <div class="agent-step-foot">
                      <span class="agent-deps">
                        {{ step.dependsOn && step.dependsOn.length
                          ? '依赖 ' + step.dependsOn.join('、')
                          : '无前置依赖' }}
                      </span>
                      <details class="agent-args">
                        <summary>查看参数</summary>
                        <pre>{{ formatArgs(step) }}</pre>
                      </details>
                    </div>

                    <label
                      v-if="step.risk === 'high' && message.state.plan.status === 'awaiting_confirmation'"
                      class="agent-approve"
                    >
                      <input
                        v-model="message.state.approvals[step.id]"
                        type="checkbox"
                        :aria-label="'单独确认高风险步骤：' + step.title"
                      />
                      <span>我已知悉风险，单独确认此高风险步骤</span>
                    </label>

                    <details
                      v-if="stepOutput(message.state, step.id)"
                      class="agent-output"
                      :open="stepStatus(message.state, step.id) === 'failed'"
                    >
                      <summary>
                        执行输出
                        <span v-if="durationText(message.state, step.id)" class="agent-duration">
                          {{ durationText(message.state, step.id) }}
                        </span>
                      </summary>
                      <pre>{{ stepOutput(message.state, step.id) }}</pre>
                    </details>
                  </li>
                </ol>

                <p v-if="message.state.error" class="agent-error" role="alert">
                  {{ message.state.error }}
                </p>
                <p
                  v-else-if="
                    message.state.plan.status === 'awaiting_confirmation' &&
                    pendingHighCount(message.state) > 0
                  "
                  class="agent-hint warn"
                >
                  还需逐项确认 {{ pendingHighCount(message.state) }} 个高风险步骤，才能执行整个计划。
                </p>

                <div
                  v-if="message.state.plan.status === 'awaiting_confirmation'"
                  class="agent-actions"
                >
                  <button
                    type="button"
                    class="agent-btn ghost"
                    :disabled="message.state.busy"
                    @click="discardPlan(message)"
                  >
                    放弃
                  </button>
                  <button
                    type="button"
                    class="agent-btn primary"
                    :disabled="!allHighApproved(message.state) || message.state.busy"
                    @click="confirmExecute(message)"
                  >
                    {{ message.state.busy ? '提交中…' : '确认并执行' }}
                  </button>
                </div>
                <p v-if="message.state.plan.status === 'cancelled'" class="agent-hint">
                  计划已放弃，未调用任何工具。
                </p>
                <p
                  v-if="message.state.plan.status === 'executing'"
                  class="agent-hint live"
                >
                  正在按依赖顺序执行，进度实时回传…
                </p>
                <p
                  v-if="message.state.plan.status === 'completed'"
                  class="agent-hint success"
                >
                  计划执行完成，共 {{ message.state.plan.steps.length }} 步。
                </p>
              </article>
            </template>

            <p
              v-else
              class="agent-bubble"
              :class="{ 'agent-bubble-error': message.kind === 'error' }"
            >
              {{ message.text }}
            </p>

            <div v-if="message.intro" class="copilot-prompts agent-prompts">
              <button
                v-for="prompt in prompts"
                :key="prompt"
                type="button"
                @click="usePrompt(prompt)"
              >
                {{ prompt }}
              </button>
            </div>
          </div>

          <div v-if="planning" class="agent-typing" role="status">
            <span></span><span></span><span></span>
            正在理解需求并生成执行计划…
          </div>
        </div>

        <footer class="agent-footer">
          <form class="copilot-input agent-input" @submit.prevent="send()">
            <input
              v-model="input"
              type="text"
              maxlength="500"
              placeholder="描述你的需求，例如：统计在线设备数量"
              aria-label="AI Agent 需求"
              :disabled="planning"
            />
            <button type="submit" :disabled="planning || !input.trim()">
              {{ planning ? '规划中' : '发送' }}
            </button>
          </form>
          <p class="agent-footnote">
            计划生成后需人工确认；高风险步骤需逐项确认，未经确认不会执行任何写操作。
          </p>
        </footer>
      </aside>
    </Transition>

    <button
      class="copilot-fab"
      type="button"
      :class="{ active: open }"
      aria-label="AI Agent"
      :aria-expanded="open"
      @click="open = !open"
    >
      <span class="copilot-orb" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none">
          <path
            d="M12 3.2l1.9 5.4 5.4 1.9-5.4 1.9L12 17.8l-1.9-5.4-5.4-1.9 5.4-1.9L12 3.2Z"
            fill="currentColor"
          />
          <path
            d="M18.8 15.2l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8.8-2.2Z"
            fill="currentColor"
            opacity=".75"
          />
        </svg>
      </span>
      <span class="copilot-label">AI Agent</span>
      <span class="copilot-beta">MCP</span>
    </button>
  </div>
</template>

<script setup>
import { nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  cancelAgent,
  executeAgent,
  fetchAgentPlan,
  planAgent
} from '../api'

const open = ref(false)
const input = ref('')
const planning = ref(false)
const bodyRef = ref(null)
const wsState = ref('offline')
const plans = reactive({})
const prompts = [
  '统计当前在线设备数量',
  '列出机场及其子设备状态',
  '查询最近的媒体文件',
  '生成一份机队健康概览'
]

let messageSeq = 1
const messages = ref([
  {
    id: messageSeq++,
    role: 'assistant',
    intro: true,
    text:
      '我是 AI Agent，可将自然语言需求转换为 MCP 工具执行计划。计划会先展示给你确认，' +
      '高风险步骤需要逐项确认，确认之后才会按依赖顺序执行。'
  }
])

const riskLabels = { low: '低风险', medium: '中风险', high: '高风险' }
const stepStatusLabels = {
  pending: '待执行',
  running: '执行中',
  success: '成功',
  failed: '失败',
  skipped: '已跳过'
}
const planStatusLabels = {
  awaiting_confirmation: '待确认',
  executing: '执行中',
  completed: '已完成',
  failed: '执行失败',
  cancelled: '已放弃',
  answered: '已回答',
  expired: '已过期'
}

let ws = null
let wsRetry = 0
let reconnectTimer = null
let disposed = false

function riskLabel(risk) {
  return riskLabels[risk] || risk
}

function stepStatusLabel(status) {
  return stepStatusLabels[status] || status
}

function planStatusLabel(status) {
  return planStatusLabels[status] || status
}

function isTerminal(status) {
  return ['completed', 'failed', 'cancelled', 'expired', 'answered'].includes(status)
}

function formatArgs(step) {
  try {
    return JSON.stringify(step.arguments || {}, null, 2)
  } catch {
    return '{}'
  }
}

function stepStatus(state, stepId) {
  return (state.stepStates[stepId] && state.stepStates[stepId].status) || 'pending'
}

function stepOutput(state, stepId) {
  const entry = state.stepStates[stepId]
  return entry ? entry.output || '' : ''
}

function durationText(state, stepId) {
  const entry = state.stepStates[stepId]
  if (!entry || !entry.durationMs) return ''
  return entry.durationMs >= 1000
    ? `${(entry.durationMs / 1000).toFixed(1)} s`
    : `${entry.durationMs} ms`
}

function pendingHighCount(state) {
  return (state.plan.highRiskStepIds || []).filter((id) => !state.approvals[id]).length
}

function allHighApproved(state) {
  return pendingHighCount(state) === 0
}

function createState(plan) {
  const stepStates = {}
  for (const step of plan.steps || []) {
    stepStates[step.id] = { status: 'pending', output: '', durationMs: 0 }
  }
  return reactive({
    plan,
    stepStates,
    approvals: {},
    busy: false,
    error: plan.error || '',
    running: plan.status === 'executing',
    pollTimer: null,
    pollAttempts: 0,
    polling: false
  })
}

function scrollToBottom() {
  nextTick(() => {
    const element = bodyRef.value
    if (element) {
      element.scrollTop = element.scrollHeight
    }
  })
}

function usePrompt(prompt) {
  input.value = prompt
  send()
}

async function send(text) {
  const content = (text === undefined ? input.value : text).trim()
  if (!content || planning.value) return
  input.value = ''
  messages.value.push({ id: messageSeq++, role: 'user', text: content })
  planning.value = true
  scrollToBottom()
  try {
    const plan = await planAgent(content)
    const state = createState(plan)
    plans[plan.planId] = state
    messages.value.push({
      id: messageSeq++,
      role: 'assistant',
      kind: 'plan',
      planId: plan.planId,
      state
    })
  } catch (error) {
    messages.value.push({
      id: messageSeq++,
      role: 'assistant',
      kind: 'error',
      text: error.message || '生成执行计划失败'
    })
  } finally {
    planning.value = false
    scrollToBottom()
  }
}

async function confirmExecute(message) {
  const state = message.state
  if (!state || state.busy) return
  state.busy = true
  state.error = ''
  // 先清空上一次进度，避免执行请求返回时覆盖已提前到达的 WebSocket 进度
  for (const step of state.plan.steps) {
    state.stepStates[step.id] = { status: 'pending', output: '', durationMs: 0 }
  }
  try {
    const approvals = (state.plan.highRiskStepIds || []).filter((id) => state.approvals[id])
    const stepIds = state.plan.steps.map((step) => step.id)
    await executeAgent(state.plan.planId, stepIds, approvals)
    state.plan.status = 'executing'
    state.running = true
    startPolling(state.plan.planId)
  } catch (error) {
    state.error = error.message || '执行请求失败'
  } finally {
    state.busy = false
    scrollToBottom()
  }
}

async function discardPlan(message) {
  const state = message.state
  if (!state || state.busy) return
  state.busy = true
  try {
    await cancelAgent(state.plan.planId)
    state.plan.status = 'cancelled'
  } catch (error) {
    state.error = error.message || '放弃计划失败'
  } finally {
    state.busy = false
    scrollToBottom()
  }
}

function applyPlan(planId, latest) {
  const state = plans[planId]
  if (!state) return
  state.plan.status = latest.status
  state.plan.error = latest.error || ''
  if (latest.answer) {
    state.plan.answer = latest.answer
  }
  state.running = latest.status === 'executing'
  for (const result of latest.results || []) {
    state.stepStates[result.stepId] = {
      status: result.status,
      output: result.output || '',
      durationMs: Math.max(0, (result.finishedAt || 0) - (result.startedAt || 0))
    }
  }
  if (isTerminal(latest.status)) {
    stopPolling(planId)
  }
  scrollToBottom()
}

async function syncPlan(planId) {
  const state = plans[planId]
  if (!state) return
  try {
    const latest = await fetchAgentPlan(planId)
    applyPlan(planId, latest)
  } catch {
    // 轮询或 WS 会继续纠正状态，忽略单次同步失败
  }
}

function startPolling(planId) {
  const state = plans[planId]
  if (!state || state.pollTimer) return
  state.pollAttempts = 0
  state.pollTimer = setInterval(async () => {
    if (state.polling) return
    state.pollAttempts += 1
    if (state.pollAttempts > 150) {
      stopPolling(planId)
      return
    }
    state.polling = true
    try {
      const latest = await fetchAgentPlan(planId)
      applyPlan(planId, latest)
    } catch {
      if (state.pollAttempts > 10) stopPolling(planId)
    } finally {
      state.polling = false
    }
  }, 2000)
}

function stopPolling(planId) {
  const state = plans[planId]
  if (!state || !state.pollTimer) return
  clearInterval(state.pollTimer)
  state.pollTimer = null
}

function handleWsMessage(raw) {
  let data
  try {
    data = JSON.parse(raw)
  } catch {
    return
  }
  if (!data || data.type !== 'agent' || !data.planId) return
  const state = plans[data.planId]
  if (!state) return
  if (data.event === 'started') {
    state.plan.status = 'executing'
    state.running = true
  } else if (data.event === 'step') {
    const previous = state.stepStates[data.stepId] || {}
    state.stepStates[data.stepId] = {
      status: data.status,
      output: data.output || previous.output || '',
      durationMs: data.durationMs || previous.durationMs || 0
    }
  } else if (data.event === 'finished') {
    state.plan.status = data.status
    state.plan.error = data.error || ''
    state.running = false
    syncPlan(data.planId)
  }
  scrollToBottom()
}

function connectWs() {
  if (disposed) return
  const protocol = window.location.protocol === 'https:' ? 'wss' : 'ws'
  try {
    ws = new WebSocket(`${protocol}://${window.location.host}/ws/telemetry`)
  } catch {
    scheduleReconnect()
    return
  }
  ws.onopen = () => {
    wsState.value = 'online'
    wsRetry = 0
  }
  ws.onmessage = (event) => handleWsMessage(event.data)
  ws.onerror = () => {
    if (ws) ws.close()
  }
  ws.onclose = () => {
    wsState.value = 'offline'
    ws = null
    scheduleReconnect()
  }
}

function scheduleReconnect() {
  if (disposed || reconnectTimer) return
  const delay = Math.min(15000, 1000 * Math.pow(2, wsRetry))
  wsRetry = Math.min(wsRetry + 1, 4)
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null
    connectWs()
  }, delay)
}

onMounted(connectWs)

onBeforeUnmount(() => {
  disposed = true
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
  if (ws) {
    ws.close()
    ws = null
  }
  for (const planId of Object.keys(plans)) {
    stopPolling(planId)
  }
})
</script>
