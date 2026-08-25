import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// [M-W7] 由 css 切换到 sass 走 SCSS 变量+按需 CSS，让 unplugin-vue-components
// 仅引入实际用到的组件样式；体积下降约 30-40%（element-plus 主题）。
// 测试环境 (VITEST) 仍禁用样式导入避免拖慢单测。
const elementPlusImportStyle = process.env.VITEST ? false : 'sass'

const manualChunks = (id) => {
  if (!id.includes('node_modules')) {
    return undefined
  }
  if (/[\\/]node_modules[\\/](vue|vue-router|pinia)[\\/]/.test(id)) {
    return 'vue-vendor'
  }
  // Do not force every Element Plus module into one vendor file. Components are
  // resolved on demand and route views are lazy; pinning them to a single chunk
  // defeats both optimizations and makes the login shell download workbench UI.
  if (/[\\/]node_modules[\\/](axios|@stomp[\\/]stompjs|sockjs-client)[\\/]/.test(id)) {
    return 'network-vendor'
  }
  return undefined
}

export default defineConfig({
  plugins: [
    vue(),
    AutoImport({
      resolvers: [ElementPlusResolver({ importStyle: elementPlusImportStyle })],
      imports: ['vue', 'vue-router', 'pinia']
    }),
    Components({
      resolvers: [ElementPlusResolver({ importStyle: elementPlusImportStyle })]
    })
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src')
    }
  },
  server: {
    port: 3000,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:18080',
        changeOrigin: true
        // 注意：后端Controller已使用 /api 前缀，无需 rewrite
      },
      '/ws': {
        target: 'ws://127.0.0.1:18080',
        ws: true,
        changeOrigin: true
      }
    }
  },
  // 优化依赖预构建，解决 EBUSY 锁定问题
  optimizeDeps: {
    include: ['vue', 'vue-router', 'pinia', 'axios', 'element-plus'],
    exclude: []
  },
  css: {
    preprocessorOptions: {
      scss: {
        api: 'modern'
      }
    }
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
    minify: 'terser',
    terserOptions: {
      compress: {
        drop_console: true,
        drop_debugger: true
      }
    },
    // [L-W5] 还原到 800kB 触发警告，避免 element-plus-vendor 真实体积被静默；超过即提示拆分
    chunkSizeWarningLimit: 800,
    rolldownOptions: {
      checks: { pluginTimings: false },
      output: {
        manualChunks
      }
    }
  },
  test: {
    environment: 'happy-dom',
    include: ['src/**/*.{test,spec}.{js,ts}', 'tests/unit/**/*.{test,spec}.{js,ts}'],
    coverage: {
      provider: 'v8',
      reporter: ['text', 'json-summary']
    }
  }
})
