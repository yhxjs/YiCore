<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <main class="auth-shell" data-testid="auth-shell">
    <aside class="auth-shell__identity">
      <div class="auth-shell__brand">
        <img
          class="auth-shell__mark"
          src="/yicore-mark.png"
          alt=""
          aria-hidden="true"
        >
        <span>
          <strong class="auth-shell__brand-name">奕枢 YiCore</strong>
          <span class="auth-shell__category">规则引擎工作台</span>
        </span>
      </div>

      <AuthFlowIllustration />

      <div class="auth-shell__statement">
        <strong>规则清晰可见<br>执行严格可控</strong>
        <span>YiCore</span>
      </div>
    </aside>

    <section class="auth-shell__workspace">
      <div class="auth-shell__content">
        <h1><slot name="title" /></h1>
        <p v-if="$slots.description" class="auth-shell__description">
          <slot name="description" />
        </p>
        <slot />
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import AuthFlowIllustration from './AuthFlowIllustration.vue'
</script>

<style scoped>
.auth-shell {
  display: grid;
  grid-template-columns: minmax(320px, 42%) minmax(0, 58%);
  width: 100%;
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--yc-color-surface);
}

.auth-shell__identity {
  position: relative;
  display: flex;
  overflow: hidden;
  flex-direction: column;
  justify-content: space-between;
  min-width: 0;
  padding: clamp(32px, 5vw, 64px);
  background: var(--yc-color-text);
  color: var(--yc-color-surface);
}

.auth-shell__brand {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 12px;
}

.auth-shell__mark {
  width: 38px;
  height: 38px;
  border-radius: var(--yc-radius-panel);
  object-fit: cover;
}

.auth-shell__brand-name,
.auth-shell__category {
  display: block;
}

.auth-shell__brand-name {
  font-size: 17px;
  font-weight: 700;
}

.auth-shell__category,
.auth-shell__statement span {
  margin-top: 3px;
  color: rgb(255 255 255 / 62%);
  font-size: 12px;
}


.auth-shell__statement {
  position: relative;
  z-index: 2;
}

.auth-shell__statement strong {
  display: block;
  color: var(--yc-color-surface);
  font-size: 22px;
  line-height: 1.4;
}

.auth-shell__workspace {
  display: grid;
  min-width: 0;
  place-items: center;
  padding: clamp(32px, 7vw, 80px);
  background: var(--yc-color-surface);
}

.auth-shell__content {
  width: min(100%, 360px);
}

.auth-shell__content h1 {
  margin: 0 0 8px;
  color: var(--yc-color-text);
  font-size: 24px;
  line-height: 1.25;
}

.auth-shell__description {
  margin: 0 0 28px;
  color: var(--yc-color-text-muted);
  font-size: 14px;
}

.auth-shell__content :deep(.auth-form .el-form-item) {
  margin-bottom: 18px;
}

.auth-shell__content :deep(.auth-form .el-form-item__label) {
  margin-bottom: 7px;
  color: var(--yc-color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.4;
}

.auth-shell__content :deep(.auth-form .el-input__wrapper) {
  min-height: 40px;
  border-radius: var(--yc-radius-control);
  box-shadow: 0 0 0 1px var(--yc-color-border-strong) inset;
  transition:
    box-shadow var(--yc-duration-fast) var(--yc-ease-out),
    background-color var(--yc-duration-fast) var(--yc-ease-out);
}

.auth-shell__content :deep(.auth-form .el-input__wrapper.is-focus) {
  box-shadow:
    0 0 0 1px var(--yc-color-primary) inset,
    0 0 0 3px rgb(49 95 213 / 16%);
}

.auth-shell__content :deep(.auth-form__submit) {
  width: 100%;
  min-height: 40px;
  margin-top: 4px;
}

.auth-shell__content :deep(.auth-form__footnote) {
  margin: 16px 0 0;
  color: var(--yc-color-text-muted);
  font-size: 12px;
  text-align: center;
}

@media (max-width: 899px) {
  .auth-shell {
    grid-template-columns: 1fr;
    grid-template-rows: 112px minmax(0, 1fr);
  }

  .auth-shell__identity {
    min-height: 112px;
    padding: 20px;
  }

  .auth-shell__statement {
    display: none;
  }

  .auth-shell__workspace {
    align-items: start;
    padding: 28px 20px 40px;
  }

  .auth-shell__content {
    width: min(100%, 420px);
    margin: 0 auto;
  }

  .auth-shell__content :deep(.auth-form .el-input__wrapper),
  .auth-shell__content :deep(.auth-form__submit) {
    min-height: 44px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .auth-shell *,
  .auth-shell *::before,
  .auth-shell *::after {
    transition-duration: 0.01ms !important;
  }

}
</style>
