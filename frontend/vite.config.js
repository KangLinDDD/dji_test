import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * FlightHub 前端组件（驾驶舱 / 航线编辑器）依赖跨域隔离能力（WASM 多线程与
 * SharedArrayBuffer）。仅为这两个独立页面下发 COOP/COEP，避免影响平台其他页面。
 */
const SDK_PAGE_PATTERN = /^\/(cockpit|wayline-editor|fly-data|sei-osd)\.html/

function sdkPageHeaders() {
  const apply = (req, res, next) => {
    if (req.url && SDK_PAGE_PATTERN.test(req.url.split('?')[0])) {
      res.setHeader('Cross-Origin-Opener-Policy', 'same-origin')
      res.setHeader('Cross-Origin-Embedder-Policy', 'credentialless')
    }
    next()
  }
  return {
    name: 'skyfalcon-sdk-page-headers',
    configureServer(server) {
      server.middlewares.use(apply)
    },
    configurePreviewServer(server) {
      server.middlewares.use(apply)
    }
  }
}

export default defineConfig({
  plugins: [vue(), sdkPageHeaders()],
  server: {
    host: '0.0.0.0',
    port: 9090,
    strictPort: true,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:9080',
        changeOrigin: true
      },
      '/ws': {
        target: 'http://127.0.0.1:9080',
        changeOrigin: true,
        ws: true
      }
    }
  }
})
