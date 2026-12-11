import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './tests',
  testMatch: 'real-backend.spec.ts',
  fullyParallel: false,
  outputDir: 'test-results/real-backend',
  reporter: 'list',
  use: {
    baseURL: 'http://127.0.0.1:4173',
    screenshot: 'off',
    trace: 'off'
  },
  webServer: {
    command: 'npm run serve -- --host 127.0.0.1 --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    env: {
      VITE_API_URL: '',
      VITE_API_PROXY_URL: process.env.YICORE_E2E_BACKEND_URL || 'http://127.0.0.1:8714'
    },
    reuseExistingServer: false,
    timeout: 120_000
  },
  projects: [{
    name: 'real-chromium',
    use: { ...devices['Desktop Chrome'], channel: 'chrome' }
  }]
})
