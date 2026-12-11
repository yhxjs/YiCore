/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { defineConfig } from '@playwright/test'
import baseConfig from './playwright.config'

export default defineConfig({
  ...baseConfig,
  testMatch: ['deployment-subpath.spec.ts', 'auth-logout.spec.ts'],
  testIgnore: ['**/unit/**', 'real-backend.spec.ts'],
  outputDir: 'test-results-subpath',
  use: { ...baseConfig.use, baseURL: 'http://127.0.0.1:4182/console/' },
  webServer: {
    command: 'npx vite build --base /console/ --outDir dist-subpath && npx vite preview --base /console/ --outDir dist-subpath --host 127.0.0.1 --port 4182 --strictPort',
    url: 'http://127.0.0.1:4182/console/',
    reuseExistingServer: false,
    timeout: 120_000
  }
})
