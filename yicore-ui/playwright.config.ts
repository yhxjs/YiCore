import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './tests',
  // 单元、真实后端和子路径部署测试使用各自配置。
  testMatch: '*.spec.ts',
  testIgnore: ['**/unit/**', 'real-backend.spec.ts', 'deployment-subpath.spec.ts'],
  fullyParallel: false,
  outputDir: 'test-results',
  reporter: 'list',
  use: {
    baseURL: 'http://127.0.0.1:4181',
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure'
  },
  webServer: {
    command: 'npm run build && npm run serve -- --host 127.0.0.1 --port 4181 --strictPort',
    url: 'http://127.0.0.1:4181',
    reuseExistingServer: false,
    timeout: 120_000
  },
  projects: [
    {
      name: 'chromium',
      use: {
        ...devices['Desktop Chrome'],
        channel: 'chrome',
        viewport: { width: 1440, height: 900 }
      }
    },
    {
      name: 'mobile-chromium',
      use: {
        ...devices['Pixel 7'],
        channel: 'chrome'
      }
    }
  ]
})
