<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content">跳到主要内容</a>
    <header class="topbar">
      <RouterLink to="/dashboard" class="brand">
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 48 48" fill="none">
            <path
              d="M15 15l18 18M33 15L15 33"
              stroke="currentColor"
              stroke-width="2.4"
              stroke-linecap="round"
              opacity=".65"
            />
            <circle cx="13" cy="13" r="4.5" stroke="currentColor" stroke-width="2.2" />
            <circle cx="35" cy="13" r="4.5" stroke="currentColor" stroke-width="2.2" />
            <circle cx="13" cy="35" r="4.5" stroke="currentColor" stroke-width="2.2" />
            <circle cx="35" cy="35" r="4.5" stroke="currentColor" stroke-width="2.2" />
            <rect x="19.5" y="19.5" width="9" height="9" rx="2.6" stroke="currentColor" stroke-width="2.2" />
          </svg>
        </span>
        <span class="brand-copy">
          <span class="brand-name">{{ platform.name }}</span>
          <span class="brand-slogan">{{ platform.slogan }}</span>
        </span>
      </RouterLink>

      <nav class="main-nav" aria-label="主导航">
        <RouterLink v-for="item in navItems" :key="item.path" :to="item.path" class="nav-item">
          <span class="nav-index">{{ item.index }}</span>
          <span>{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div class="topbar-right">
        <div class="system-status">
          <span class="status-dot"></span>
          系统在线
        </div>
        <div class="user-chip" :title="`${user.displayName}（${user.account}）`">
          <span class="user-avatar">{{ initials }}</span>
          <span class="user-copy">
            <span class="user-name">{{ user.displayName }}</span>
            <span class="user-account">{{ user.account }} · {{ user.role }}</span>
          </span>
        </div>
      </div>
    </header>

    <main id="main-content" class="page-stage" tabindex="-1">
      <RouterView v-slot="{ Component }">
        <Transition name="page" mode="out-in">
          <component :is="Component" />
        </Transition>
      </RouterView>
    </main>

    <AiCopilot />
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watchEffect } from 'vue'
import { useRoute } from 'vue-router'
import AiCopilot from '../components/AiCopilot.vue'
import { FALLBACK_PLATFORM, FALLBACK_USER, fetchCurrentUser, fetchPlatformInfo } from '../api'

const navItems = [
  { index: '01', label: '数据看板', path: '/dashboard' },
  { index: '02', label: '设备管理', path: '/devices' },
  { index: '03', label: '驾驶舱', path: '/cockpit' },
  { index: '04', label: '航线编辑器', path: '/routes' },
  { index: '05', label: '任务管理', path: '/tasks' },
  { index: '06', label: 'SEI 与 OSD', path: '/sei-osd' },
  { index: '07', label: '媒体管理', path: '/media' }
]

const route = useRoute()
const platform = ref({ ...FALLBACK_PLATFORM })
const user = ref({ ...FALLBACK_USER })

const initials = computed(() => {
  const source = user.value.account || user.value.displayName || 'U'
  const parts = source.split(/[^a-zA-Z0-9]+/).filter(Boolean)
  if (parts.length >= 2) {
    return (parts[0][0] + parts[1][0]).toUpperCase()
  }
  return source.slice(0, 2).toUpperCase()
})

watchEffect(() => {
  const pageTitle = route.meta.title
  document.title = pageTitle
    ? `${pageTitle} · ${platform.value.shortName} 无人机管理平台`
    : platform.value.name
})

onMounted(async () => {
  const [platformInfo, currentUser] = await Promise.all([fetchPlatformInfo(), fetchCurrentUser()])
  platform.value = { ...FALLBACK_PLATFORM, ...platformInfo }
  user.value = { ...FALLBACK_USER, ...currentUser }
})
</script>
