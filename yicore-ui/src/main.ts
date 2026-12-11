/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import 'element-plus/theme-chalk/dark/css-vars.css'
import '@/assets/styles/app.scss'

const reportGlobalError = (message: string, error: unknown): void => {
  console.error(`[yicore] ${message}`, error)
}

interface ErroringComponentInstance {
  $options?: { name?: string }
}

const globalErrorHandler = (
  err: unknown,
  instance: ErroringComponentInstance | null,
  info: string
): void => {
  reportGlobalError(`Unhandled component error (${info})`, err)
  if (instance) {
    reportGlobalError(`Occurred in component: ${instance.$options?.name ?? 'anonymous'}`, err)
  }
}

const installGlobalGuards = (app: ReturnType<typeof createApp>): void => {
  app.config.errorHandler = globalErrorHandler
  window.addEventListener('unhandledrejection', (event) => {
    reportGlobalError('Unhandled promise rejection', event.reason)
  })
  window.addEventListener('error', (event) => {
    reportGlobalError(`Uncaught error: ${event.message}`, event.error)
  })
}

const app = createApp(App)
const pinia = createPinia()

installGlobalGuards(app)
app.use(pinia)
app.use(router)
app.mount('#app')
