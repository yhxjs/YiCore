import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import path from 'path'
import { fileURLToPath } from 'url'
import viteCompression from 'vite-plugin-compression'
import Components from 'unplugin-vue-components/vite'
import AutoImport from 'unplugin-auto-import/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import ElementPlusStyles from 'unplugin-element-plus/vite'

export default ({ mode }: { mode: string }) => {
  const root = process.cwd()
  const env = loadEnv(mode, root)
  const { VITE_VERSION, VITE_PORT, VITE_BASE_URL, VITE_API_URL, VITE_API_PREFIX, VITE_API_PROXY_URL } = env

  // 内部 API 地址不进构建日志（CI/构建产物外泄面）；仅本地开发打印
  if (mode === 'development') {
    console.log(`API_URL = ${VITE_API_URL}`)
    console.log(`VERSION = ${VITE_VERSION}`)
  }

  return defineConfig({
    define: {
      __APP_VERSION__: JSON.stringify(VITE_VERSION)
    },
    base: VITE_BASE_URL,
    server: {
      port: Number(VITE_PORT),
      host: true,
      proxy: VITE_API_PROXY_URL
        ? {
            // 后端也挂在 /api/**，不做 path rewrite
            [VITE_API_PREFIX || '/api']: {
              target: VITE_API_PROXY_URL,
              changeOrigin: true
            }
          }
        : undefined
    },
    resolve: {
      alias: {
        // 保留库的 lib 类型声明，运行时统一到 ES 实现，避免 Anchor 带入第二套 LogicFlow。
        '@logicflow/core/lib/view/Anchor': '@logicflow/core/es/view/Anchor',
        '@': fileURLToPath(new URL('./src', import.meta.url)),
        '@views': resolvePath('src/views'),
        '@imgs': resolvePath('src/assets/images'),
        '@icons': resolvePath('src/assets/icons'),
        '@utils': resolvePath('src/utils'),
        '@stores': resolvePath('src/store'),
        '@styles': resolvePath('src/assets/styles')
      }
    },
    build: {
      target: 'es2015',
      outDir: 'dist',
      manifest: true,
      chunkSizeWarningLimit: 500,
      rollupOptions: {
        output: {
          onlyExplicitManualChunks: true,
          manualChunks(id) {
            const modulePath = id.replace(/\\/g, '/')
            if (modulePath.includes('/node_modules/@logicflow/core/')) return 'graph-core'
            if (/\/node_modules\/mobx(?:-preact|-utils)?\//.test(modulePath)) return 'graph-state'
            if (modulePath.includes('/node_modules/lodash-es/')) return 'lodash'
          }
        }
      },
      minify: 'terser',
      terserOptions: {
        compress: {
          // 全局错误报告依赖 console.error，不能使用 drop_console。
          pure_funcs: ['console.log', 'console.debug', 'console.info'],
          drop_debugger: true
        }
      },
      dynamicImportVarsOptions: {
        warnOnError: true,
        exclude: [],
        include: ['src/views/**/*.vue']
      },
    },
    plugins: [
      vue(),
      AutoImport({
        imports: ['vue', 'vue-router', 'pinia', '@vueuse/core'],
        dts: 'src/types/import/auto-imports.d.ts',
        resolvers: [ElementPlusResolver()],
        eslintrc: {
          enabled: false,
          filepath: './.auto-import.json',
          globalsPropValue: true
        }
      }),
      Components({
        dirs: ['src/components'],
        dts: 'src/types/import/components.d.ts',
        resolvers: [ElementPlusResolver()]
      }),
      ElementPlusStyles(),
      viteCompression({
        verbose: false,
        disable: false,
        algorithm: 'gzip',
        ext: '.gz',
        threshold: 10240,
        deleteOriginFile: false
      })
    ],
    optimizeDeps: {
      include: [
        'vue',
        'vue-router',
        'pinia',
        'axios',
        '@vueuse/core',
        '@iconify/vue',
        '@element-plus/icons-vue',
        'element-plus',
        '@logicflow/core',
        'jsonc-parser',
        're2js',
        'zod'
      ]
    },
    css: {
      preprocessorOptions: {
        scss: {
          additionalData: ``
        }
      }
    }
  })
}

function resolvePath(paths: string) {
  return path.resolve(__dirname, paths)
}
