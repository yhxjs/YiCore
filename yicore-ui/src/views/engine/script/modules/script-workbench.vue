<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section
    ref="workbenchRef"
    v-loading="initialLoading"
    class="script-workbench"
    data-testid="script-workbench"
    @keydown="handleWorkbenchKeydown"
  >
    <ElForm
      ref="formRef"
      :model="form"
      :rules="rules"
      :disabled="mode === 'add' && submitting"
      label-position="top"
      class="script-workbench__form"
    >
      <header class="script-workbench__header">
        <ElTooltip content="返回脚本列表">
          <ElButton
            class="script-workbench__back"
            :icon="ArrowLeft"
            aria-label="返回脚本列表"
            @click="requestClose"
          />
        </ElTooltip>

        <div class="script-workbench__identity">
          <div class="script-workbench__title-row">
            <h1>{{ workspaceTitle }}</h1>
            <template v-if="mode === 'edit'">
              <ElTag size="small" :type="form.enable === 1 ? 'success' : 'info'">
                {{ form.enable === 1 ? '启用' : '停用' }}
              </ElTag>
              <ElTag size="small" :type="publishMeta.type">{{ publishMeta.label }}</ElTag>
              <ElTag v-if="form.draftVersionNo != null" size="small" type="warning">
                草稿 v{{ form.draftVersionNo }}
              </ElTag>
            </template>
          </div>
          <p v-if="mode === 'edit'" class="script-workbench__subtitle">
            <span class="mono">{{ form.scriptCode || '-' }}</span>
            <span aria-hidden="true">·</span>
            <span>{{ updateSummary }}</span>
          </p>
        </div>

        <div class="script-workbench__actions">
          <template v-if="mode === 'edit'">
            <ElTooltip
              :content="workflow.validateBlockReason || '校验当前草稿版本'"
              placement="bottom"
            >
              <span class="script-workbench__action-trigger">
                <ElButton
                  :icon="CircleCheck"
                  :loading="validating"
                  :disabled="!canEdit || Boolean(workflow.validateBlockReason) || busy"
                  aria-label="校验脚本"
                  @click="handleValidate"
                >
                  校验脚本
                </ElButton>
              </span>
            </ElTooltip>
            <ElButton
              type="primary"
              :icon="Check"
              :loading="submitting"
              :disabled="!canEdit || !dirty || busy"
              aria-label="保存草稿"
              @click="handleSubmit"
            >
              保存草稿
            </ElButton>
            <ElTooltip
              :content="workflow.publishBlockReason || '发布当前已校验版本'"
              placement="bottom"
            >
              <span class="script-workbench__action-trigger">
                <ElButton
                  type="success"
                  :icon="Promotion"
                  :loading="publishing"
                  :disabled="!canPublish || Boolean(workflow.publishBlockReason) || busy"
                  aria-label="发布版本"
                  @click="handlePublish"
                >
                  发布版本
                </ElButton>
              </span>
            </ElTooltip>
          </template>
          <ElButton
            v-else
            type="primary"
            :icon="DocumentAdd"
            :loading="submitting"
            :disabled="!canEdit || !dirty || busy"
            aria-label="创建脚本"
            @click="handleSubmit"
          >
            创建脚本
          </ElButton>
        </div>
      </header>

      <div class="script-workbench__body">
        <section class="script-editor" aria-label="代码编辑区">
          <div class="script-editor__toolbar">
            <span class="script-editor__file">
              <span class="script-editor__language-mark">{{ languageMark }}</span>
              <span class="mono">{{ fileName }}</span>
            </span>
            <span class="script-editor__toolbar-spacer" />
            <ElButton
              v-if="!form.scriptData.trim()"
              text
              :icon="DocumentAdd"
              @click="insertSample"
            >
              填入示例
            </ElButton>
            <span>{{ languageLabel }}</span>
            <span>UTF-8</span>
          </div>

          <ElFormItem prop="scriptData" class="script-editor__form-item">
            <div class="script-editor__surface">
              <pre ref="gutterRef" class="script-editor__gutter" aria-hidden="true">{{ lineNumbers }}</pre>
              <textarea
                ref="editorRef"
                v-model="form.scriptData"
                class="script-editor__textarea"
                aria-label="脚本正文"
                :placeholder="scriptPlaceholder"
                :readonly="editingLocked"
                spellcheck="false"
                wrap="off"
                @scroll="syncEditorScroll"
                @focus="enableEditorTabCapture"
                @keydown="handleEditorKeydown"
              />
            </div>
          </ElFormItem>
        </section>

        <aside class="script-inspector" aria-label="脚本检查器">
          <section v-if="mode === 'edit'" class="script-inspector__section">
            <h2><ElIcon><Operation /></ElIcon>发布流程</h2>
            <ol class="script-flow">
              <li
                v-for="(step, index) in flowSteps"
                :key="step.key"
                :class="flowStepClass(index)"
                :aria-current="flowStepClass(index).isCurrent ? 'step' : undefined"
              >
                <span class="script-flow__marker">
                  <ElIcon v-if="flowStepClass(index).isDone"><Check /></ElIcon>
                  <ElIcon v-else-if="flowStepClass(index).isFailed"><CloseBold /></ElIcon>
                  <span v-else>{{ index + 1 }}</span>
                </span>
                <span>{{ step.label }}</span>
              </li>
            </ol>
          </section>

          <section class="script-inspector__section">
            <h2><ElIcon><Setting /></ElIcon>脚本信息</h2>
            <div class="script-inspector__fields">
              <ElFormItem label="脚本 Code" prop="scriptCode" class="is-wide">
                <ElInput
                  v-model="form.scriptCode"
                  aria-label="脚本 Code"
                  placeholder="全局唯一 Code"
                  maxlength="128"
                  :disabled="mode === 'edit' || editingLocked"
                />
              </ElFormItem>
              <ElFormItem label="脚本名称" prop="scriptName" class="is-wide">
                <ElInput
                  v-model="form.scriptName"
                  aria-label="脚本名称"
                  placeholder="展示名称"
                  maxlength="255"
                />
              </ElFormItem>
              <ElFormItem label="语言" prop="language">
                <ElSelect v-model="form.language" aria-label="脚本语言"
                  placeholder="请选择脚本语言" class="w-full">
                  <ElOption label="Groovy" value="groovy" />
                  <ElOption label="JavaScript" value="js" />
                </ElSelect>
              </ElFormItem>
              <ElFormItem label="运行状态" prop="enable">
                <ElSwitch
                  v-model="form.enable"
                  :active-value="1"
                  :inactive-value="0"
                  active-text="启用"
                  inactive-text="停用"
                  aria-label="脚本运行状态"
                />
              </ElFormItem>
            </div>
          </section>

          <section v-if="mode === 'edit'" class="script-inspector__section">
            <h2><ElIcon><Tickets /></ElIcon>版本信息</h2>
            <dl class="script-versions">
              <div>
                <dt>当前草稿</dt>
                <dd>{{ form.draftVersionNo == null ? '-' : `v${form.draftVersionNo}` }}</dd>
              </div>
              <div>
                <dt>已发布</dt>
                <dd>{{ form.publishedVersionNo == null ? '-' : `v${form.publishedVersionNo}` }}</dd>
              </div>
            </dl>
            <div class="script-inspector__status-row">
              <span>发布状态</span>
              <ElTag size="small" :type="publishMeta.type">{{ publishMeta.label }}</ElTag>
            </div>
          </section>

          <section class="script-inspector__section">
            <h2><ElIcon><InfoFilled /></ElIcon>语法速查</h2>
            <ul class="script-help">
              <li v-for="line in helpLines" :key="line">
                <ElIcon><Check /></ElIcon><span>{{ line }}</span>
              </li>
            </ul>
          </section>
        </aside>
      </div>

      <footer class="script-workbench__statusbar" aria-live="polite">
        <span :class="['script-save-state', `is-${saveStateTone}`]">
          <ElIcon v-if="dirty"><Warning /></ElIcon>
          <ElIcon v-else-if="form.publishStatus === 'VALIDATE_FAILED'"><CloseBold /></ElIcon>
          <ElIcon v-else><CircleCheck /></ElIcon>
          {{ saveStateText }}
        </span>
        <span v-if="mode === 'edit' && form.draftVersionNo !== form.publishedVersionNo">
          草稿较已发布版本有变更
        </span>
        <span class="script-workbench__metrics">
          {{ editorMetrics.lines }} 行 · {{ editorMetrics.characters }} 字符
        </span>
      </footer>
    </ElForm>
  </section>
</template>

<script setup lang="ts">
  import {
    ArrowLeft,
    Check,
    CircleCheck,
    CloseBold,
    DocumentAdd,
    InfoFilled,
    Operation,
    Promotion,
    Setting,
    Tickets,
    Warning
  } from '@element-plus/icons-vue'
  import {
    useScriptWorkbench,
    type ScriptWorkbenchEmit,
    type ScriptWorkbenchProps
  } from './use-script-workbench'

  defineOptions({ name: 'ScriptWorkbench' })

  const props = withDefaults(defineProps<ScriptWorkbenchProps>(), {
    scriptData: undefined
  })
  const emit = defineEmits<ScriptWorkbenchEmit>()

  const {
    workbenchRef,
    formRef,
    editorRef,
    gutterRef,
    initialLoading,
    submitting,
    validating,
    publishing,
    form,
    rules,
    dirty,
    busy,
    editingLocked,
    canEdit,
    canPublish,
    languageLabel,
    languageMark,
    fileName,
    workspaceTitle,
    publishMeta,
    updateSummary,
    lineNumbers,
    editorMetrics,
    workflow,
    flowSteps,
    saveStateText,
    saveStateTone,
    scriptPlaceholder,
    helpLines,
    flowStepClass,
    syncEditorScroll,
    handleEditorKeydown,
    enableEditorTabCapture,
    handleWorkbenchKeydown,
    insertSample,
    handleSubmit,
    handleValidate,
    handlePublish,
    requestClose
  } = useScriptWorkbench(props, emit)
</script>

<style scoped src="./script-workbench.css" />
