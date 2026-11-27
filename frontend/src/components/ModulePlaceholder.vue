<template>
  <section class="module-view">
    <header class="module-header">
      <div class="module-heading">
        <span class="module-eyebrow">{{ eyebrow }}</span>
        <h1>{{ title }}</h1>
        <p>{{ subtitle }}</p>
      </div>
      <span class="module-code">{{ code }}</span>
    </header>

    <div class="module-stage">
      <div class="stage-brackets" aria-hidden="true">
        <span class="bracket tl"></span>
        <span class="bracket tr"></span>
        <span class="bracket bl"></span>
        <span class="bracket br"></span>
      </div>

      <div class="stage-empty">
        <div class="stage-icon" aria-hidden="true">
          <svg viewBox="0 0 48 48" fill="none">
            <path d="M24 9l15 8-15 8-15-8 15-8Z" stroke="currentColor" stroke-width="2" stroke-linejoin="round" />
            <path d="M9 24l15 8 15-8" stroke="currentColor" stroke-width="2" stroke-linejoin="round" opacity=".6" />
            <path d="M9 31l15 8 15-8" stroke="currentColor" stroke-width="2" stroke-linejoin="round" opacity=".35" />
          </svg>
        </div>
        <h2>页面框架已就绪</h2>
        <p>{{ hint }}</p>
        <span class="stage-badge">内容待填充</span>
      </div>

      <footer class="stage-footer">
        <span>布局容器 · 组件插槽 · 数据接口预留</span>
        <span>v0.1.0</span>
      </footer>
    </div>
  </section>
</template>

<script setup>
defineProps({
  eyebrow: { type: String, default: 'MODULE' },
  title: { type: String, required: true },
  subtitle: { type: String, default: '' },
  code: { type: String, default: '' },
  hint: { type: String, default: '该模块的页面内容将在后续迭代中接入。' }
})
</script>
