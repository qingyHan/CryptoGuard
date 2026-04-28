import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

const elementPlusImportStyle = process.env.VITEST ? false : 'css'

const manualChunks = (id) => {
  if (!id.includes('node_modules')) {
    return undefined
  }
  if (/[\\/]node_modules[\\/](vue|vue-router|pinia)[\\/]/.test(id)) {
    return 'vue-vendor'
  }
  if (/[\\/]node_modules[\\/]element-plus[\\/]/.test(id)) {
    return 'element-plus-vendor'
  }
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
        target: 'http://localhost:18080',
        changeOrigin: true
        // 注意：后端Controller已使用 /api 前缀，无需 rewrite
      },
      '/ws': {
        target: 'ws://localhost:18080',
        ws: true,
        changeOrigin: true
      }
    }
  },
  // 优化依赖预构建，解决 EBUSY 锁定问题
  optimizeDeps: {
    include: [
      'vue',
      'vue-router',
      'pinia',
      'axios',
      'element-plus'
    ],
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
    chunkSizeWarningLimit: 1500,
    rollupOptions: {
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
