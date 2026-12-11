<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="detail-panel" data-testid="trace-detail-panel">
    <header class="detail-header">
      <div class="detail-title">
        <div class="title-line">
          <h2>{{ detail?.chainName || detail?.chainCode || '轨迹详情' }}</h2>
          <ElTag
            v-if="detail"
            data-testid="trace-status"
            :type="statusMeta.tone"
            effect="light"
            size="small"
          >
            {{ statusMeta.label }}
          </ElTag>
        </div>
        <span class="title-trace-id">{{ detail?.traceId || '等待选择轨迹' }}</span>
      </div>
      <ElButton
        v-if="showClose"
        class="close-action"
        text
        aria-label="关闭轨迹详情"
        @click="emit('close')"
      >
        <ElIcon><Close /></ElIcon>
      </ElButton>
    </header>

    <div v-if="loading" class="detail-loading" aria-label="正在加载轨迹详情">
      <ElSkeleton animated :rows="8" />
    </div>

    <div v-else-if="error" class="detail-state" role="alert">
      <WarningFilled class="state-icon state-icon-danger" />
      <strong>轨迹详情加载失败</strong>
      <span>{{ error }}</span>
      <ElButton type="primary" plain @click="emit('retry')">
        <ElIcon><Refresh /></ElIcon>
        重新加载
      </ElButton>
    </div>

    <ElTabs v-else-if="detail" v-model="activeTab" class="detail-tabs">
      <ElTabPane label="可视化轨迹" name="visual" lazy>
        <TraceVisualization v-if="activeTab === 'visual'" :detail="detail" />
      </ElTabPane>
      <ElTabPane label="概览" name="overview">
        <div class="tab-content overview-content">
          <section class="detail-section">
            <h3>执行身份</h3>
            <dl class="fact-grid identity-facts">
              <div>
                <dt>链标识</dt>
                <dd class="font-mono">{{ detail.chainCode }}</dd>
              </div>
              <div data-testid="trace-chain-version">
                <dt>固定版本</dt>
                <dd class="font-mono">{{ detail.chainVersion }}</dd>
              </div>
              <div v-if="detail.compiledHash !== null" class="fact-wide" data-testid="trace-compiled-hash">
                <dt>编译哈希</dt>
                <dd class="font-mono break-anywhere">{{ detail.compiledHash }}</dd>
              </div>
              <div class="fact-wide">
                <dt>traceId</dt>
                <dd class="font-mono break-anywhere">{{ detail.traceId }}</dd>
              </div>
            </dl>
          </section>

          <section class="detail-section">
            <h3>执行信息</h3>
            <dl class="fact-grid">
              <div><dt>执行结果</dt><dd>{{ outcomeLabel }}</dd></div>
              <div><dt>耗时</dt><dd class="font-mono">{{ durationLabel }}</dd></div>
              <div><dt>操作人</dt><dd>{{ detail.operatorName || '-' }}</dd></div>
              <div><dt>执行模式</dt><dd>{{ detail.executeMode || '-' }}</dd></div>
              <div><dt>开始时间</dt><dd>{{ detail.startTime || '-' }}</dd></div>
              <div><dt>结束时间</dt><dd>{{ detail.endTime || '-' }}</dd></div>
              <div v-if="detail.lastEventSequence !== null"><dt>最后事件序列</dt><dd>{{ detail.lastEventSequence }}</dd></div>
            </dl>
          </section>

          <section v-if="detail.errorMsg" class="detail-section error-summary">
            <h3>错误摘要</h3>
            <p>{{ detail.errorMsg }}</p>
          </section>

          <section class="detail-section">
            <div class="section-heading">
              <h3>本页事件摘要</h3>
              <span>{{ eventSummary.length }} 项</span>
            </div>
            <ol v-if="eventSummary.length" class="summary-events">
              <li
                v-for="event in eventSummary"
                :key="`${event.stepOrder}-${event.eventType}`"
                data-testid="trace-event-summary"
              >
                <span class="event-sequence">#{{ event.stepOrder }}</span>
                <span class="event-name font-mono">{{ event.eventType }}</span>
                <span class="event-node">{{ event.nodeName || event.nodeId || '-' }}</span>
                <span class="event-duration">
                  {{ event.durationMs != null ? `${event.durationMs} ms` : '-' }}
                </span>
              </li>
            </ol>
            <div v-else class="inline-empty" data-testid="trace-empty-summary">
              {{ emptyEventsMessage }}
            </div>
          </section>
        </div>
      </ElTabPane>

      <ElTabPane label="事件" name="events">
        <div class="tab-content events-content">
          <div class="events-heading">
            <span>真实事件</span>
            <span>第 {{ pageCursors.length }} 页 · {{ currentSteps.length }} / {{ stepTotal }}</span>
          </div>
          <ol v-if="currentSteps.length" class="event-list">
            <li
              v-for="event in currentSteps"
              :key="`${event.stepOrder}-${event.eventType}`"
              class="event-row"
              data-testid="trace-event"
            >
              <div class="event-marker" :class="`marker-${eventTone(event)}`" />
              <article>
                <div class="event-row-heading">
                  <span class="event-sequence">#{{ event.stepOrder }}</span>
                  <strong class="event-name font-mono">{{ event.eventType }}</strong>
                  <span class="event-label">{{ eventLabel(event.eventType) }}</span>
                  <ElTag
                    v-if="event.success != null"
                    :type="event.success === 1 ? 'success' : 'danger'"
                    size="small"
                    effect="plain"
                  >
                    {{ event.success === 1 ? '成功' : '失败' }}
                  </ElTag>
                </div>
                <div class="event-meta">
                  <span v-if="event.componentPath?.length">{{ event.componentPath.join(' → ') }}</span>
                  <span v-if="event.nodeName">{{ event.nodeName }}</span>
                  <span v-if="event.nodeId" class="font-mono">节点 {{ event.nodeId }}</span>
                  <span v-if="event.nodeType">类型 {{ event.nodeType }}</span>
                  <span v-if="event.attempt > 0">尝试 {{ event.attempt }}</span>
                  <span v-if="event.durationMs != null">{{ event.durationMs }} ms</span>
                  <span>{{ formatEventTime(event) || '-' }}</span>
                </div>
                <p v-if="decisionSummary(event)" class="decision-summary">{{ decisionSummary(event) }}</p>
                <p v-if="event.errorMsg" class="event-error">{{ event.errorMsg }}</p>
                <pre v-if="hasDetail(event.detailJson)" class="raw-pre event-detail">{{ formatJson(event.detailJson) }}</pre>
              </article>
            </li>
          </ol>
          <div v-else class="detail-state compact-state" data-testid="trace-empty-events">
            {{ emptyEventsMessage }}
          </div>
          <div v-if="pageError" class="event-page-error" role="alert">{{ pageError }}</div>
          <div
            v-if="pageCursors.length > 1 || hasMore"
            ref="pager"
            class="events-pager"
            :aria-busy="pageLoading"
          >
            <ElButton
              data-page-direction="previous"
              :disabled="pageLoading || pageCursors.length === 1"
              @click="previousPage"
            >
              <ElIcon><ArrowLeft /></ElIcon>上一页
            </ElButton>
            <ElButton
              data-page-direction="next"
              :disabled="pageLoading || !hasMore"
              @click="nextPage"
            >
              下一页<ElIcon><ArrowRight /></ElIcon>
            </ElButton>
          </div>
        </div>
      </ElTabPane>

      <ElTabPane label="数据" name="data">
        <div class="tab-content data-content">
          <section class="payload-section">
            <h3>请求 JSON</h3>
            <pre class="raw-pre">{{ formatJson(detail.requestJson) }}</pre>
          </section>
          <section class="payload-section">
            <h3>响应 JSON</h3>
            <pre class="raw-pre">{{ formatJson(detail.responseJson) }}</pre>
          </section>
          <section class="payload-section">
            <h3>错误堆栈</h3>
            <pre class="raw-pre">{{ detail.errorStack || '-' }}</pre>
          </section>
        </div>
      </ElTabPane>
    </ElTabs>

    <div v-else class="detail-state">
      <span>选择一条轨迹查看详情</span>
    </div>
  </section>
</template>

<script setup lang="ts">
  import { computed, defineAsyncComponent, nextTick, onUnmounted, ref, watch } from 'vue'
  import { ArrowLeft, ArrowRight, Close, Refresh, WarningFilled } from '@element-plus/icons-vue'
  import {
    ElButton,
    ElIcon,
    ElSkeleton,
    ElTabPane,
    ElTabs,
    ElTag
  } from 'element-plus'
  import type {
    TraceEventType,
    YcExecStepVO,
    YcTraceDetailVO
  } from '@/api/engine/trace'
  import { fetchTraceDetail } from '@/api/engine/trace'
  import {
    formatTraceStatus,
    summarizeTraceEvents,
    type TraceStatusTone
  } from './trace-workspace'

  defineOptions({ name: 'TraceDetailPanel' })
  const TraceVisualization = defineAsyncComponent(() => import('./trace-visualization.vue'))

  interface Props {
    detail: YcTraceDetailVO | null
    loading: boolean
    error: string | null
    showClose?: boolean
  }

  interface Emits {
    (event: 'retry'): void
    (event: 'close'): void
  }

  const props = withDefaults(defineProps<Props>(), {
    showClose: false
  })
  const emit = defineEmits<Emits>()
  const activeTab = ref('overview')
  const currentSteps = ref<YcExecStepVO[]>([])
  const stepTotal = ref(0)
  const hasMore = ref(false)
  const pageCursors = ref([0])
  const pageLoading = ref(false)
  const pageError = ref<string | null>(null)
  const pager = ref<HTMLElement | null>(null)
  let pageController: AbortController | null = null

  const EVENT_LABELS: Record<TraceEventType, string> = {
    CHAIN_STARTED: '链开始',
    CHAIN_FINISHED: '链结束',
    NODE_STARTED: '节点开始',
    NODE_SUCCEEDED: '节点成功',
    NODE_FAILED: '节点失败',
    NODE_INPUT: '节点输入',
    NODE_OUTPUT: '节点输出',
    DECISION_EVALUATED: '业务判定',
    ATTEMPT_STARTED: '尝试开始',
    ATTEMPT_FINISHED: '尝试结束',
    BRANCH_STARTED: '分支开始',
    BRANCH_FINISHED: '分支结束',
    LOOP_ITERATION_STARTED: '循环迭代开始',
    LOOP_ITERATION_FINISHED: '循环迭代结束',
    SCRIPT_PROCESS_STARTED: '脚本进程开始',
    SCRIPT_PROCESS_FINISHED: '脚本进程结束',
    CONTEXT_PATCH_APPLIED: '上下文补丁已应用'
  }

  const statusMeta = computed(() =>
    props.detail ? formatTraceStatus(props.detail) : { label: '-', tone: 'info' as const }
  )
  const eventSummary = computed(() => summarizeTraceEvents(currentSteps.value))
  const outcomeLabel = computed(() => {
    if (props.detail?.success === 1) return '成功'
    if (props.detail?.success === 0) return '失败'
    return '未确定'
  })
  const durationLabel = computed(() =>
    props.detail?.durationMs != null ? `${props.detail.durationMs} ms` : '-'
  )
  const emptyEventsMessage = computed(() => {
    if (props.detail?.traceStatus === 'INCOMPLETE') return '轨迹不完整，缺失事件不会被补齐'
    if (props.detail?.traceStatus === 'UNKNOWN') return '轨迹状态未知，未伪造缺失事件'
    return '暂无事件数据'
  })

  const eventLabel = (type: TraceEventType) => EVENT_LABELS[type]
  const decisionSummary = (event: YcExecStepVO) => {
    if (event.eventType !== 'DECISION_EVALUATED') return ''
    try {
      const details = JSON.parse(event.detailJson) as Record<string, unknown>
      if (details.decisionType === 'IF') {
        if (details.selectedBranch === 'NO_OP') return '条件未选择可执行分支'
        return details.conditionResult === true ? '条件成立，进入 THEN 分支' : '条件不成立，进入 ELSE 分支'
      }
      if (details.decisionType === 'SWITCH') {
        if (details.defaultSelected === true) return details.selectedBranch === 'NO_OP' ? '未匹配分支，无默认分支' : '未匹配条件，进入默认分支'
        return `匹配第 ${Number(details.selectedCaseIndex) + 1} 个分支`
      }
      if (typeof details.decisionRuleId === 'string') {
        const ids = Array.isArray(details.decisionRuleIds) ? details.decisionRuleIds.filter(value => typeof value === 'string') : [details.decisionRuleId]
        const rule = `规则 ${ids.join('、')}`
        const outcome = details.decisionRuleSelected === true
          ? `已选中${Array.isArray(details.decisionResultCodes) ? ` · ${details.decisionResultCodes.join('、')}` : details.decisionResultCode ? ` · ${details.decisionResultCode}` : ''}`
          : details.decisionRuleHit === true ? '条件命中，按策略未选中' : '条件未命中'
        return [rule, outcome, typeof details.decisionRuleReason === 'string' ? details.decisionRuleReason : ''].filter(Boolean).join(' · ')
      }
    } catch { return '' }
    return ''
  }
  const eventTone = (event: YcExecStepVO): TraceStatusTone => {
    if (event.success === 0 || event.eventType === 'NODE_FAILED') return 'danger'
    if (event.success === 1) return 'success'
    if (event.eventType.endsWith('_STARTED')) return 'primary'
    return 'info'
  }
  const formatEventTime = (event: YcExecStepVO) => {
    const start = event.startTime || ''
    const end = event.endTime || ''
    if (start && end && start !== end) return `${start} ~ ${end}`
    return start || end
  }
  const hasDetail = (value: string) => value.trim() !== '' && value.trim() !== '{}'
  const formatJson = (value?: string | null) => {
    if (!value) return '-'
    try {
      return JSON.stringify(JSON.parse(value), null, 2)
    } catch {
      return value
    }
  }

  const loadPage = async (cursor: number, cursors: number[], direction: 'next' | 'previous') => {
    const traceId = props.detail?.traceId
    if (!traceId || pageLoading.value) return
    pageController?.abort()
    const controller = new AbortController()
    pageController = controller
    pageLoading.value = true
    pageError.value = null
    try {
      const response = await fetchTraceDetail(
        traceId, controller.signal, cursor === 0 ? undefined : cursor
      )
      if (controller.signal.aborted || pageController !== controller
          || props.detail?.traceId !== traceId) return
      currentSteps.value = response.steps
      stepTotal.value = response.stepTotal
      hasMore.value = response.hasMore
      pageCursors.value = cursors
      pageLoading.value = false
      await nextTick()
      const focusDirection = direction === 'previous' || hasMore.value ? 'next' : 'previous'
      pager.value?.querySelector<HTMLButtonElement>(
        `[data-page-direction="${focusDirection}"]`
      )?.focus()
    } catch {
      if (!controller.signal.aborted && pageController === controller) {
        pageError.value = '事件页加载失败，请重试'
      }
    } finally {
      if (pageController === controller) {
        pageController = null
        pageLoading.value = false
      }
    }
  }

  const nextPage = () => {
    const cursor = currentSteps.value.at(-1)?.stepOrder
    if (cursor != null && hasMore.value) {
      void loadPage(cursor, [...pageCursors.value, cursor], 'next')
    }
  }

  const previousPage = () => {
    if (pageCursors.value.length > 1) {
      const cursors = pageCursors.value.slice(0, -1)
      void loadPage(cursors.at(-1) ?? 0, cursors, 'previous')
    }
  }

  watch(
    () => props.detail,
    detail => {
      pageController?.abort()
      pageController = null
      pageLoading.value = false
      pageError.value = null
      currentSteps.value = detail?.steps ?? []
      stepTotal.value = detail?.stepTotal ?? 0
      hasMore.value = detail?.hasMore ?? false
      pageCursors.value = [0]
      activeTab.value = detail?.graphs.length ? 'visual' : 'overview'
    },
    { immediate: true }
  )

  onUnmounted(() => pageController?.abort())
</script>

<style scoped src="./trace-detail-panel.css" />
