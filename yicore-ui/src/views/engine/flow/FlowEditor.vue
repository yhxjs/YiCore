<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="flow-editor" v-loading="loading">
    <header class="editor-header">
      <div class="title-group"><ElButton @click="close">返回列表</ElButton><div><div class="title-row"><h1>{{ name || subject }}<span v-if="component" class="editor-kind">{{ decisionTable ? '决策表' : '组件规则' }}</span></h1><ElButton v-if="editable" link type="primary" :disabled="busy" @click="openInfo">编辑信息</ElButton></div><p role="status">{{ dirty ? '有未保存修改' : '草稿已保存' }}<span v-if="publishedVersion"> · 已发布 v{{ publishedVersion }}</span></p></div></div>
      <div class="toolbar"><ElButton v-if="!component" :disabled="busy" @click="openJson">JSON 协议</ElButton>
        <ElButton v-if="component && editable" :disabled="busy" @click="openDecisionTable">{{ decisionTable ? '编辑决策表' : '决策表规则' }}</ElButton>
        <ElButton :disabled="busy || historyIndex === 0 || !editable" @click="undo">撤销</ElButton><ElButton :disabled="busy || historyIndex >= history.length - 1 || !editable" @click="redo">重做</ElButton>
        <ElButton v-if="!component" :disabled="busy" @click="loadVersions">历史版本</ElButton>
        <ElDropdown v-if="component" trigger="click" :disabled="busy" @command="editorCommand"><ElButton :disabled="busy">更多操作</ElButton><template #dropdown><ElDropdownMenu>
          <ElDropdownItem command="json">JSON 协议</ElDropdownItem><ElDropdownItem command="versions">历史版本</ElDropdownItem>
          <ElDropdownItem v-if="can('flow:validate')" command="validate">校验规则</ElDropdownItem><ElDropdownItem v-if="can('flow:debug')" command="regression">回归样例</ElDropdownItem>
        </ElDropdownMenu></template></ElDropdown>
        <ElButton v-if="can('flow:debug')" :disabled="busy || (!component && dirty)" @click="openSamples(false)">样例试跑</ElButton>
        <ElButton v-if="!component && can('flow:debug')" :disabled="busy || dirty" @click="regressionOpen = true">回归样例</ElButton>
        <ElButton v-if="!component && editable && user.hasPermission('component:edit')" :disabled="busy || dirty" @click="selecting = !selecting">{{ selecting ? '取消选择片段' : '选择片段' }}</ElButton>
        <ElButton v-if="selecting" :disabled="busy || dirty || !marked.length || !user.hasPermission('component:publish')" @click="extractionOpen = true">提取为组件（{{ marked.length }}）</ElButton>
        <ElButton v-if="editable" :loading="busy && action === 'save'" :disabled="busy" @click="save">保存草稿</ElButton>
        <ElButton v-if="!component && can('flow:validate')" :loading="busy && action === 'validate'" :disabled="busy || dirty" @click="validate">校验流程</ElButton>
        <ElButton v-if="!component && can('flow:execute')" :disabled="busy" title="试跑已发布版本" @click="goDebug">去试跑</ElButton>
        <ElButton v-if="can('flow:publish')" type="primary" :loading="busy && action === 'publish'" :disabled="publishDisabled" :title="component ? '自动保存并校验，通过后发布' : undefined" @click="publish">{{ component ? '发布组件' : '发布流程' }}</ElButton>
      </div>
    </header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon role="alert" />
    <ElAlert v-else-if="validation?.success && !dirty" :title="validation.version === publishedRuleVersion ? `当前${subject}已发布。` : `校验通过，可发布当前已保存的${subject}。`" type="success" :closable="false" show-icon />
    <p v-if="referencesLoading" role="status">正在加载引用字段…</p>
    <ElAlert v-if="referenceError" :title="referenceError" type="error" :closable="false" role="alert"><ElButton link @click="loadReferencedContracts">重新加载引用字段</ElButton></ElAlert>
    <p v-if="component" class="help">拖入节点、手动连线，再填写参数。试跑和发布时会保存当前修改，发布前自动校验。</p>
    <nav class="scope-nav" aria-label="画布层级">
      <button type="button" :aria-current="scopeCrumbs.length ? undefined : 'page'" @click="leaveScope(0)">{{ subject }}画布</button>
      <template v-for="(crumb, index) in scopeCrumbs" :key="crumb.id"><span class="scope-separator" aria-hidden="true">›</span><button type="button" :aria-current="index === scopeCrumbs.length - 1 ? 'page' : undefined" @click="leaveScope(index + 1)"><span>{{ crumb.name }}</span><small>{{ crumb.id }}</small></button></template>
    </nav>
    <ElButton class="mobile-panel-toggle" :aria-expanded="nodePanelOpen" aria-controls="editor-node-panel" @click="nodePanelOpen = !nodePanelOpen">{{ nodePanelOpen ? '收起节点面板' : '展开节点面板' }}</ElButton>
    <div class="editor-workspace" :class="{ 'has-selection': !!activeNode, 'is-panel-collapsed': !nodePanelOpen }">
      <aside id="editor-node-panel" class="node-sidebar" :aria-label="component ? '规则节点' : '流程节点'">
        <RulePalette :component="component" :in-loop="scopePath.length > 0" :disabled="!canAdd" @add="addTemplate" @subjects-loaded="actionSubjects = $event" />
        <p class="help palette-help">拖入节点后，从端口手动连线。</p>
        <h2>节点列表</h2>
        <ElInput v-model="nodeQuery" clearable aria-label="搜索节点列表" placeholder="搜索名称、ID、动作" />
        <p v-if="selecting" class="help">勾选连续的步骤，包含条件的片段需选齐分支和后续共同步骤。</p>
        <nav class="node-list" aria-label="节点列表"><div v-for="{ node, title, subtitle } in listedNodes" :key="node.id" class="node-row"><ElCheckbox v-if="selecting && !['START', 'END'].includes(node.kind)" :model-value="marked.includes(node.id)" :aria-label="`封装选择${node.name}`" @update:model-value="toggleMarked(node.id)" /><button type="button" :class="{ selected: selected === node.id, invalid: diagnostics.some(d => d.nodeId === node.id) }" :aria-pressed="selected === node.id" @click="canvas?.focusNode(node.id)"><span>{{ title }}</span><small v-if="subtitle">{{ subtitle }}</small></button></div></nav>
        <p v-if="!listedNodes.length" class="help node-list-empty" role="status">{{ nodeQuery.trim() ? '当前层无匹配节点' : '当前层暂无节点' }}</p>
      </aside>
      <main class="graph-area"><FlowCanvas v-if="draft" ref="canvas" :model-value="document" :component="component" :scope-key="scopeKey" :action-subjects="actionSubjects" :readonly="!editable || busy || selecting || componentPickerOpen" :selected="selected" :selected-edge="selectedEdge" :marked="selecting ? marked : []" :errors="diagnostics.flatMap(d => d.nodeId ? [d.nodeId] : [])" @update:model-value="replaceDocument" @select-node="selecting ? toggleMarked($event) : select($event)" @select-edge="selectEdge" @clear-selection="clearSelection" @delete-selection="removeSelection" @add-node="addTemplate" @enter-loop="enterLoop" /></main>
      <aside v-if="activeNode" class="configuration" aria-label="节点信息">
        <h2 class="configuration-title">节点信息</h2>
        <ElAlert v-if="shortcutError" :title="shortcutError" type="warning" :closable="false" role="alert" />
        <ElForm :disabled="!editable || busy" label-position="top">
            <ElFormItem label="步骤名称"><ElInput v-model="activeNode.name" aria-label="步骤名称" placeholder="填写业务步骤名称" maxlength="128" @change="checkpoint" /></ElFormItem>
            <template v-if="activeNode.kind === 'START'"><h2>输入字段</h2><p v-if="component" class="help">也可以在节点参数旁点击“设为组件输入”，自动创建字段并关联。</p><SchemaDefinitionEditor :model-value="document.inputSchema" :label="`${subject}输入`" root :compact="component" @update:model-value="updateSchema('inputSchema', $event)" /></template>
            <template v-else-if="activeNode.kind === 'END'"><h2>输出字段</h2>
              <div v-if="component" class="output-shortcut"><ElSelect v-model="outputSourceKey" aria-label="输出来源字段" placeholder="选择输入或已连接节点的字段" filterable clearable><ElOption v-for="source in sources.filter(s => s.binding.path?.length)" :key="source.key" :label="source.label" :value="source.key" /></ElSelect><ElButton :disabled="!outputSourceKey" @click="addSelectedOutput">添加为输出</ElButton></div>
              <SchemaDefinitionEditor :model-value="document.outputSchema" :label="`${subject}输出`" root :compact="component" @update:model-value="updateSchema('outputSchema', $event)" /></template>
            <template v-else-if="activeNode.kind === 'COMPONENT'">
              <ElFormItem label="业务组件"><div class="component-choice"><strong>{{ activeComponent?.name || activeNode.componentCode || '尚未选择组件' }}</strong><ElButton @click="openComponentPicker(activeNode.id)">选择业务组件</ElButton></div></ElFormItem>
              <ElFormItem label="固定版本"><ElSelect :model-value="activeNode.componentVersion" aria-label="组件固定版本" placeholder="选择组件版本" @update:model-value="selectComponentVersion">
                <ElOption v-for="component in componentVersions" :key="component.version" :label="`v${component.version}`" :value="component.version" />
              </ElSelect></ElFormItem>
              <p v-if="activeComponent" class="help">{{ activeComponent.description }}</p>
              <ElAlert v-if="activeNode.componentCode && !activeComponent && !loading && !referencesLoading" title="当前组件版本不可用或无权查看，请重新选择。" type="warning" :closable="false" />
            </template>
            <template v-else-if="activeNode.kind === 'DATA'">
              <ElFormItem label="数据操作"><ElSelect :model-value="activeNode.operationCode" aria-label="选择数据操作" placeholder="请选择，可输入名称或编码搜索" filterable remote remote-show-suffix :remote-method="searchOperations" :loading="operationsLoading" @update:model-value="selectOperation">
                <ElOption v-for="operation in operationCatalog" :key="operation.id" :label="`${operation.name} · ${operation.type}`" :value="operation.code"><span>{{ operation.name }} · {{ operation.type }}</span><small class="operation-code">{{ operation.code }}</small></ElOption>
                <template #label="{ label }">{{ activeOperation ? `${activeOperation.name} · ${activeOperation.type}` : label }}</template>
                <template #empty><p class="operation-empty">{{ operationsLoading ? '正在加载数据操作…' : operationError || (operationQuery ? '未找到匹配的数据操作' : '暂无已授权的可用数据操作') }}</p></template>
                <template v-if="operationsHaveMore" #footer><ElButton link type="primary" :loading="operationsLoading" @click="searchOperations(operationQuery, operationPage + 1)">加载更多数据操作</ElButton></template>
              </ElSelect></ElFormItem>
              <p v-if="operationError" class="error" role="alert">{{ operationError }}</p>
              <ElFormItem label="固定版本"><ElSelect :model-value="activeNode.operationVersion" aria-label="数据操作固定版本" placeholder="选择操作版本" @update:model-value="patchNode({ operationVersion: $event })"><ElOption v-for="operation in operationVersions" :key="operation.version" :label="`v${operation.version}`" :value="operation.version" /></ElSelect></ElFormItem>
              <p v-if="activeOperation" class="help">{{ activeOperation.description }}</p><ElAlert v-if="activeNode.operationCode && !activeOperation && !operationsLoading && !referencesLoading" title="当前数据操作版本不可用或无权查看，请重新选择。" type="warning" :closable="false" />
            </template>
            <template v-else-if="activeNode.kind === 'ATOMIC' || activeNode.kind === 'SCRIPT'">
              <AtomicNodeEditor :node="activeNode" @patch="patchNode" @subjects-loaded="actionSubjects = $event"><FlowNodeBindings v-if="bindingSchema" :key="activeNode.id" :schema="bindingSchema" :inputs="activeNode.inputs" :sources="sources" :expose-inputs="component && !scopePath.length" @bind="setBinding" @expose="exposeInput" /></AtomicNodeEditor>
            </template>
            <template v-else-if="loopKinds.includes(activeNode.kind)">
              <ElButton type="primary" plain @click="enterLoop(activeNode.id)">进入循环体</ElButton>
              <ElFormItem label="执行上限"><ElInputNumber :model-value="activeNode.loop?.maxIterations ?? 100" :min="1" :max="1000" aria-label="循环执行上限" @update:model-value="patchLoop({ maxIterations: $event ?? 100 })" /></ElFormItem>
              <ElFormItem v-if="activeNode.kind === 'FOR'" label="循环次数"><FlowBindingEditor :model-value="activeNode.loop?.times" :schema="{ type: 'integer', minimum: 0, maximum: activeNode.loop?.maxIterations ?? 100 }" label="循环次数" :sources="sources" @update:model-value="patchLoop({ times: $event })" /></ElFormItem>
              <ElFormItem v-if="activeNode.kind === 'ITERATOR'" label="迭代列表"><ElSelect :model-value="loopSourceKey" aria-label="迭代列表" placeholder="选择列表字段" @update:model-value="setLoopSource"><ElOption v-for="source in sources.filter(s => fieldType(s.schema) === 'array')" :key="source.key" :label="source.label" :value="source.key" /></ElSelect></ElFormItem>
              <template v-if="activeNode.kind === 'WHILE'"><p class="help">首次使用循环输入判断，每轮用循环体输出更新状态。条件不满足时结束。</p><FlowConditionEditor :model-value="activeNode.condition ?? { logic: 'RULE', operator: 'EQ' }" :sources="whileSources" @update:model-value="patchNode({ condition: $event })" /></template>
              <h2>循环体输入</h2><SchemaDefinitionEditor :model-value="activeNode.loop!.body.inputSchema" label="循环体输入" root @update:model-value="updateLoopInput" />
              <h2>每轮输出</h2><SchemaSummary :schema="activeNode.loop!.body.outputSchema" />
            </template>
            <template v-else-if="activeNode.kind === 'SWITCH'"><ElFormItem label="分支来源"><FlowBindingEditor :model-value="activeNode.selector" :schema="{ type: 'string' }" label="分支来源" :sources="sources" :allow-processing="false" @update:model-value="patchNode({ selector: $event })" /></ElFormItem><ElFormItem label="分支值"><ElSelect :model-value="activeNode.cases ?? []" multiple filterable allow-create default-first-option aria-label="分支值" placeholder="输入分支值后回车" @update:model-value="patchNode({ cases: $event })" /></ElFormItem></template>
            <template v-else-if="activeNode.kind === 'HALT'"><ElFormItem label="终止状态"><ElSelect :model-value="activeNode.haltStatus ?? 'SUCCESS'" placeholder="选择终止状态" @update:model-value="patchNode({ haltStatus: $event })"><ElOption label="成功终止" value="SUCCESS" /><ElOption label="失败终止" value="FAILED" /></ElSelect></ElFormItem></template>
            <FlowMappingEditor v-else-if="activeNode.kind === 'MAP'" :key="activeNode.id" :node="activeNode" :sources="sources" :expose-inputs="component && !scopePath.length" @patch="patchNode" @expose="exposeInput" />
            <template v-else-if="component && activeNode.kind === 'COLLECTION'">
              <ComponentCollectionEditor :node="activeNode" :sources="sources" :list-sources="sources.filter(s => s.binding.kind !== 'ITEM' && fieldType(s.schema) === 'array' && s.schema.items && fieldType(s.schema.items) === 'object')" @patch="patchNode" />
              <h2>每条记录的输出</h2><SchemaDefinitionEditor :model-value="activeNode.outputSchema ?? emptyObjectSchema()" label="记录输出" root @update:model-value="patchNode({ outputSchema: $event })" />
            </template>
            <FlowConditionEditor v-else-if="activeNode.kind === 'IF'" :model-value="activeNode.condition ?? { logic: 'RULE', operator: 'EQ' }" :sources="sources" @update:model-value="patchNode({ condition: $event })" />
            <p v-else-if="activeNode.kind === 'JUMP'" class="help">直接跳转到目标步骤；跳过的步骤不会执行。目标不能指向自身或上游步骤。</p>
            <FlowNodeBindings v-if="bindingSchema && !['ATOMIC', 'SCRIPT', 'MAP'].includes(activeNode.kind)" :key="activeNode.id" :schema="bindingSchema" :inputs="activeNode.inputs" :sources="sources" :title="['END', 'HALT'].includes(activeNode.kind) ? '输出来源' : '参数填写'" :expose-inputs="component && !scopePath.length && !['END', 'HALT'].includes(activeNode.kind)" @bind="setBinding" @expose="exposeInput" />
            <template v-if="activeNode.kind !== 'END'">
              <ElFormItem v-for="port in nextPorts" :key="port.value" :label="port.label">
                <ElSelect :model-value="document.edges.find(e => e.source === activeNode!.id && (e.port || 'NEXT') === port.value)?.target" :aria-label="port.label" placeholder="选择后续步骤" filterable clearable @update:model-value="setNext(port.value, $event)">
                  <ElOption v-for="node in destinations" :key="node.id" :label="node.name" :value="node.id" />
                </ElSelect>
              </ElFormItem>
            </template>
            <template v-if="activeComponent"><h2>公开输出</h2><SchemaSummary :schema="activeComponent.outputSchema" /></template>
            <template v-if="activeOperation"><h2>公开输出</h2><SchemaSummary :schema="activeOperation.outputSchema" /></template>
            <div class="node-actions" v-if="!['START', 'END'].includes(activeNode.kind)"><ElButton v-if="!loopKinds.includes(activeNode.kind)" @click="copyNode">复制步骤</ElButton><ElButton type="danger" plain @click="removeNode">删除步骤</ElButton></div>
        </ElForm>
      </aside>
    </div>
    <div v-if="diagnostics.length" class="diagnostics" role="status"><h2>需要处理的配置</h2><ul><li v-for="(diagnostic, index) in diagnostics" :key="index"><button v-if="diagnostic.nodeId" type="button" @click="select(diagnostic.nodeId)">{{ nodeName(diagnostic.nodeId) }}<span v-if="diagnostic.field"> · {{ diagnostic.field }}</span>：{{ diagnostic.message }}</button><span v-else>{{ diagnostic.message }}</span></li></ul></div>
    <ElDialog v-model="infoOpen" :title="`编辑${subject}信息`" width="min(520px, 94vw)" :close-on-click-modal="false" destroy-on-close>
      <ElForm :disabled="!editable || busy" label-position="top" @submit.prevent="applyInfo">
        <ElFormItem :label="`${subject}名称`" :error="infoError" required><ElInput v-model="infoForm.name" :aria-label="`${subject}名称`" :placeholder="`填写${subject}名称`" maxlength="128" @input="infoError = ''" /></ElFormItem>
        <template v-if="component">
          <ElFormItem label="组件编码"><ElInput :model-value="componentDraft?.draft.code" aria-label="组件编码" disabled /></ElFormItem>
          <ElFormItem label="组件说明"><ElInput v-model="infoForm.description" aria-label="组件说明" type="textarea" :rows="3" maxlength="1000" /></ElFormItem>
          <ElFormItem label="分类"><ElInput v-model="infoForm.category" aria-label="分类" maxlength="64" :disabled="decisionTable" /></ElFormItem>
        </template>
      </ElForm>
      <p class="help">确认后，点击“保存草稿”保存修改。</p>
      <template #footer><ElButton @click="infoOpen = false">取消</ElButton><ElButton type="primary" :disabled="!editable || busy" @click="applyInfo">确定</ElButton></template>
    </ElDialog>
    <ElDrawer v-model="jsonOpen" title="JSON 通信协议 · 2.0" size="min(800px, 100vw)"><p class="help">画布与 JSON 使用同一份规则。应用 JSON 后，可保存草稿或发布。</p><ElInput v-model="jsonText" type="textarea" :rows="26" aria-label="规则 JSON" :readonly="!editable" spellcheck="false" /><ElAlert v-if="jsonError" :title="jsonError" type="error" :closable="false" /><ElButton type="primary" :disabled="!editable || busy" @click="applyJson">应用 JSON 到画布</ElButton></ElDrawer>
    <ElDrawer v-model="decisionTableOpen" :title="decisionTable ? '编辑决策表' : '决策表规则'" size="min(1120px, 100vw)" destroy-on-close>
      <ElAlert v-if="!decisionTable" title="应用后会替换当前组件规则画布。可先撤销；保存后可通过历史版本恢复。" type="warning" :closable="false" />
      <FlowDecisionTableEditor v-if="tableDraft" :model-value="tableDraft" :disabled="!editable || busy" @update:model-value="tableDraft = $event" />
      <ElButton type="primary" :disabled="!editable || busy || !tableDraft || !!tableValidation" @click="applyDecisionTable">{{ decisionTable ? '应用决策表修改' : '应用决策表到画布' }}</ElButton>
      <ElAlert v-if="tableValidation" :title="tableValidation" type="error" :closable="false" />
      <ElAlert v-if="tableError" :title="tableError" type="error" :closable="false" />
    </ElDrawer>
    <FlowComponentPicker v-model="componentPickerOpen" :busy="busy" :error="componentPickerError" @choose="chooseComponent" />
    <ElDrawer v-model="versionsOpen" :title="component ? '规则历史版本' : '流程版本'" size="min(900px, 100vw)"><p class="help">恢复后会生成待校验草稿。当前线上版本继续运行。</p>
      <section v-if="component" class="component-references">
        <div class="version-compare"><h3>被哪些流程引用</h3><ElSelect v-model="referenceVersion" aria-label="查看引用的决策表版本" placeholder="选择版本" @change="loadComponentReferences"><ElOption v-for="row in versions" :key="row.version" :label="`v${row.version}`" :value="row.version" /></ElSelect></div>
        <ElAlert v-if="componentReferencesError" :title="componentReferencesError" type="error" :closable="false" />
        <ElTable :data="componentReferences" :loading="componentReferencesLoading" size="small" empty-text="此版本尚未被可查看的流程引用"><ElTableColumn prop="flowName" label="流程" min-width="180" /><ElTableColumn prop="flowCode" label="流程编码" min-width="150" /><ElTableColumn label="来源版本"><template #default="{ row }">{{ row.source === 'DRAFT' ? '草稿' : `v${row.flowVersion}` }}</template></ElTableColumn></ElTable>
      </section>
      <div v-if="versions.length > 1" class="version-compare">
        <ElSelect v-model="baselineVersion" aria-label="对比基准版本" placeholder="基准版本"><ElOption v-for="version in comparisonVersions" :key="version" :label="versionLabel(version)" :value="version" /></ElSelect>
        <ElSelect v-model="candidateVersion" aria-label="对比目标版本" placeholder="目标版本"><ElOption v-for="version in comparisonVersions" :key="version" :label="versionLabel(version)" :value="version" /></ElSelect>
        <ElButton type="primary" :disabled="busy || !baselineVersion || !candidateVersion || baselineVersion === candidateVersion" :loading="busy && action === 'compare'" @click="compareVersions">对比版本</ElButton>
      </div>
      <ElAlert v-if="versionDiff" :title="`v${versionDiff.baseVersion} → v${versionDiff.targetVersion}：节点 ${versionDiff.nodeChanges.length} 项、连线 ${versionDiff.edgeChanges.length} 项${versionDiff.inputContractChanged || versionDiff.outputContractChanged ? '，公开契约已变化' : ''}${versionDiff.limitsChanged ? '，执行限额已变化' : ''}`" type="info" :closable="false" />
      <ElTable v-if="versionDiff?.nodeChanges.length" :data="versionDiff.nodeChanges" size="small" empty-text="没有结构变化"><ElTableColumn prop="id" label="节点 ID" min-width="150" /><ElTableColumn label="变更"><template #default="{ row }">{{ versionChangeLabel(row.change) }}</template></ElTableColumn><ElTableColumn label="类型"><template #default="{ row }">{{ row.beforeKind || '—' }} → {{ row.afterKind || '—' }}</template></ElTableColumn><ElTableColumn label="变化内容" min-width="180"><template #default="{ row }">{{ row.changedParts.length ? row.changedParts.join('、') : '—' }}</template></ElTableColumn></ElTable>
      <ElTable v-if="versionDiff?.edgeChanges.length" :data="versionDiff.edgeChanges" size="small"><ElTableColumn prop="id" label="连线 ID" min-width="150" /><ElTableColumn label="变更"><template #default="{ row }">{{ versionChangeLabel(row.change) }}</template></ElTableColumn></ElTable>
      <h3 v-if="versionDiff?.inputFieldChanges.length">输入字段契约变化</h3>
      <ElTable v-if="versionDiff?.inputFieldChanges.length" :data="versionDiff.inputFieldChanges" size="small"><ElTableColumn prop="path" label="字段" min-width="180" /><ElTableColumn label="变更"><template #default="{ row }">{{ versionChangeLabel(row.change) }}</template></ElTableColumn><ElTableColumn label="类型"><template #default="{ row }">{{ row.beforeType || '—' }} → {{ row.afterType || '—' }}</template></ElTableColumn><ElTableColumn label="必填"><template #default="{ row }">{{ row.beforeRequired ? '是' : '否' }} → {{ row.afterRequired ? '是' : '否' }}</template></ElTableColumn><ElTableColumn label="敏感"><template #default="{ row }">{{ row.beforeSensitive ? '是' : '否' }} → {{ row.afterSensitive ? '是' : '否' }}</template></ElTableColumn></ElTable>
      <h3 v-if="versionDiff?.outputFieldChanges.length">输出字段契约变化</h3>
      <ElTable v-if="versionDiff?.outputFieldChanges.length" :data="versionDiff.outputFieldChanges" size="small"><ElTableColumn prop="path" label="字段" min-width="180" /><ElTableColumn label="变更"><template #default="{ row }">{{ versionChangeLabel(row.change) }}</template></ElTableColumn><ElTableColumn label="类型"><template #default="{ row }">{{ row.beforeType || '—' }} → {{ row.afterType || '—' }}</template></ElTableColumn><ElTableColumn label="必填"><template #default="{ row }">{{ row.beforeRequired ? '是' : '否' }} → {{ row.afterRequired ? '是' : '否' }}</template></ElTableColumn><ElTableColumn label="敏感"><template #default="{ row }">{{ row.beforeSensitive ? '是' : '否' }} → {{ row.afterSensitive ? '是' : '否' }}</template></ElTableColumn></ElTable>
      <ElAlert v-if="versionComparison" :title="`回归样例对比 ${versionComparison.complete ? '已完成' : '未完整完成'}：${versionComparison.behaviorChangedCount} 个样例的执行结果发生变化`" :type="versionComparison.complete ? 'success' : 'warning'" :closable="false" />
      <ElTable v-if="versionComparison" :data="versionComparison.cases" size="small"><ElTableColumn prop="name" label="样例" min-width="140" /><ElTableColumn label="基准符合预期"><template #default="{ row }">{{ row.baselineMatchesExpected == null ? '未执行' : row.baselineMatchesExpected ? '是' : '否' }}</template></ElTableColumn><ElTableColumn label="目标符合预期"><template #default="{ row }">{{ row.candidateMatchesExpected == null ? '未执行' : row.candidateMatchesExpected ? '是' : '否' }}</template></ElTableColumn><ElTableColumn label="行为变化"><template #default="{ row }">{{ row.behaviorChanged == null ? row.status === 'TIMED_OUT' ? '超时' : '未执行' : row.behaviorChanged ? '是' : '否' }}</template></ElTableColumn></ElTable>
      <div v-if="!component && candidateVersion && can('flow:debug')" class="version-compare">
        <ElSelect v-model="shadowEnvironment" aria-label="影子执行环境">
          <ElOption label="开发环境历史输入" value="development" />
          <ElOption label="测试环境历史输入" value="test" />
          <ElOption label="生产环境历史输入" value="production" />
        </ElSelect>
        <ElButton :disabled="busy" :loading="busy && action === 'shadow'" @click="runShadow">影子执行候选版</ElButton>
        <span class="help">最近 30 天最多 10 条；仅使用脱敏输入和录制输出，不调用外部系统。</span>
      </div>
      <ElAlert v-if="shadowReport" :title="`影子执行 ${shadowReport.complete ? '已完成' : '部分不可比较'}：比较 ${shadowReport.comparedCount}/${shadowReport.scannedCount} 条，行为变化 ${shadowReport.behaviorChangedCount} 条`" :type="shadowReport.complete ? 'info' : 'warning'" :closable="false" />
      <ElTable v-if="shadowReport" :data="shadowReport.cases" size="small" empty-text="所选环境最近 30 天没有可用执行记录。"><ElTableColumn prop="startedAt" label="执行时间" width="170" /><ElTableColumn prop="sourceVersion" label="原版本" width="90" /><ElTableColumn label="候选结果"><template #default="{ row }">{{ shadowStatusLabel(row.status) }}</template></ElTableColumn><ElTableColumn label="行为变化"><template #default="{ row }">{{ row.behaviorChanged == null ? '未比较' : row.behaviorChanged ? '是' : '否' }}</template></ElTableColumn><ElTableColumn label="移除敏感字段" prop="sensitiveFieldsOmitted" width="130" /></ElTable>
      <ElTable :data="versions" empty-text="尚无通过编译的版本"><ElTableColumn prop="version" label="版本" width="80" /><ElTableColumn prop="name" :label="`${subject}名称`" /><ElTableColumn label="操作" width="110"><template #default="{ row }"><ElButton :disabled="!editable || busy" link type="primary" @click="restore(row.version)">恢复为草稿</ElButton></template></ElTableColumn></ElTable>
    </ElDrawer>
    <ElDrawer v-model="previewOpen" title="样例试跑" size="min(620px, 100vw)"><FlowPreviewPanel v-if="draft" :key="draft.revision" :draft="draft" :component="component" :components="known" :operations="knownOperations" @locate="previewOpen = false; select($event)" /></ElDrawer>
    <ElDrawer v-model="regressionOpen" title="回归样例" size="min(620px, 100vw)" destroy-on-close><FlowRegressionPanel v-if="draft" :draft="draft" :component="component" :editable="editable" /></ElDrawer>
    <ElCollapse v-if="component && can('flow:publish')"><ElCollapseItem title="版本可用状态" name="lifecycle"><ComponentLifecyclePanel :key="`${id}-${publishedVersion}`" :id="id" @changed="emit('saved')" /></ElCollapseItem></ElCollapse>
    <ElDrawer v-model="extractionOpen" title="提取为组件" size="min(600px, 100vw)" destroy-on-close><FlowExtractionPanel v-if="draft" :draft="draft" :node-ids="marked" @extracted="extracted" /></ElDrawer>
  </section>
</template>
<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isAxiosError } from 'axios'
import { useUserStore } from '@/store/modules/user'
import * as api from '@/api/engine/business-flow'
import * as componentApi from '@/api/engine/business-component'
import ComponentLifecyclePanel from '../component/ComponentLifecyclePanel.vue'
import ComponentCollectionEditor from '../component/ComponentCollectionEditor.vue'
import { fetchBusinessComponentContract, type BusinessComponent } from '@/api/engine/business-component'
import { fetchOperations, type OperationContract } from '@/api/engine/data-access'
import type { YcActionSubjectVO } from '@/api/engine/action'
import type { BusinessFlowDocument, BusinessFlowNode, FlowBinding, FlowDraft, FlowNodeKind, FlowValidation, FlowVersion, FlowDiagnostic } from '@/types/engine/business-flow'
import type { FlowShadowReport, FlowVersionComparison, FlowVersionDiff } from '@/api/engine/business-flow'
import { emptyObjectSchema, fieldType, type FieldSchema } from '@/types/engine/field-schema'
import SchemaDefinitionEditor from '@/components/schema/SchemaDefinitionEditor.vue'
import SchemaSummary from '@/components/schema/SchemaSummary.vue'
import FlowCanvas from './FlowCanvas.vue'
import FlowDecisionTableEditor from './FlowDecisionTableEditor.vue'
import { nodePresentation, matchesNode } from './flow-presentation'
import RulePalette from './RulePalette.vue'
import AtomicNodeEditor from './AtomicNodeEditor.vue'
import { parseFlowDocument } from './flow-protocol'
import { compileDecisionTable, emptyDecisionTable, readDecisionTable, validateDecisionTable, type DecisionTableDefinition } from './decision-table'
import FlowBindingEditor from './FlowBindingEditor.vue'
import FlowMappingEditor from './FlowMappingEditor.vue'
import FlowNodeBindings from './FlowNodeBindings.vue'
import FlowConditionEditor from './FlowConditionEditor.vue'
import FlowComponentPicker from './FlowComponentPicker.vue'
import FlowPreviewPanel from './FlowPreviewPanel.vue'
import FlowRegressionPanel from './FlowRegressionPanel.vue'
import FlowExtractionPanel from './FlowExtractionPanel.vue'
import { emptyFlow, clone, nodeLabels as flowLabels, insertNode, fieldSources, targetNodes, setTarget, stepKinds, controlKinds, loopKinds, nodePorts, allNodes, exposeComponentInput, addOutputField, type NodeTemplate, type NodePosition } from './flow-model'
import { useFlowReferenceContracts } from './use-flow-reference-contracts'
const props = defineProps<{ id: string; component?: boolean; decisionTable?: boolean }>()
const router = useRouter()
const subject = props.decisionTable ? '决策表' : props.component ? '组件' : '流程'
const nodeLabels = props.component ? { ...flowLabels, START: '组件输入', END: '组件输出', MAP: '清洗与映射' } : flowLabels
const componentDraft = ref<componentApi.ComponentDraft>(), description = ref(''), category = ref('')
const publishedVersion = computed(() => props.component ? componentDraft.value?.publishedVersion : draft.value?.publishedVersion)
const publishedRuleVersion = computed(() => props.component ? componentDraft.value?.rules.publishedVersion : draft.value?.publishedVersion)
const regressionOpen = ref(false)
const emit = defineEmits<{ close: []; saved: [] }>()
const user = useUserStore(), draft = ref<FlowDraft>(), rootDocument = ref<BusinessFlowDocument>(emptyFlow()), name = ref(''), baseline = ref('')
const loading = ref(false), busy = ref(false), error = ref(''), action = ref(''), selected = ref<string>()
const infoOpen = ref(false), infoError = ref(''), infoForm = ref({ name: '', description: '', category: '' })
function openInfo() { infoForm.value = { name: name.value, description: description.value, category: category.value }; infoError.value = ''; infoOpen.value = true }
function applyInfo() {
  if (!editable.value || busy.value) return
  if (!infoForm.value.name.trim()) { infoError.value = `请填写${subject}名称。`; return }
  name.value = infoForm.value.name.trim(); description.value = infoForm.value.description; category.value = infoForm.value.category
  checkpoint(); infoOpen.value = false
}
const selectedEdge = ref<string>()
watch(selected, () => { selectedEdge.value = undefined }, { flush: 'sync' })
const validation = ref<FlowValidation | null>(null), diagnostics = ref<FlowDiagnostic[]>([]), history = ref<string[]>([]), historyIndex = ref(0)
const versions = ref<FlowVersion[]>([]), versionsOpen = ref(false)
const deployments = ref<api.FlowDeployment[]>([])
const baselineVersion = ref<number>(), candidateVersion = ref<number>()
const comparisonVersions = computed(() => [...new Set([
  ...versions.value.map(row => row.version),
  ...deployments.value.flatMap(row => row.version ? [row.version] : [])
])].sort((left, right) => right - left))
function versionLabel(version: number) {
  const environments = deployments.value.filter(row => row.version === version).map(row => row.name)
  return environments.length ? `v${version} · 当前${environments.join('、')}部署` : `v${version}`
}
const versionDiff = ref<FlowVersionDiff>(), versionComparison = ref<FlowVersionComparison>()
const shadowEnvironment = ref<FlowShadowReport['environmentCode']>('production'), shadowReport = ref<FlowShadowReport>()
const referenceVersion = ref<number>(), componentReferences = ref<{ flowCode: string; flowName: string; flowVersion: number | null; source: 'DRAFT' | 'VERSION' }[]>([])
const componentReferencesLoading = ref(false), componentReferencesError = ref('')
function versionChangeLabel(change: string) { return ({ ADDED: '新增', REMOVED: '移除', UPDATED: '修改' } as Record<string, string>)[change] ?? change }
const operationCatalog = ref<OperationContract[]>([]), operationsLoading = ref(false)
const { known, knownOperations, loading: referencesLoading, error: referenceError, remember, rememberOperations, load: loadContracts, loadComponentVersions, loadOperationVersions } = useFlowReferenceContracts()
const actionSubjects = ref<YcActionSubjectVO[]>([])
const canvas = ref<InstanceType<typeof FlowCanvas>>(), nodeQuery = ref('')
const nodePanelOpen = ref(true)
const operationQuery = ref(''), operationPage = ref(1), operationsHaveMore = ref(false), operationError = ref('')
const previewOpen = ref(false)
const selecting = ref(false), marked = ref<string[]>([]), extractionOpen = ref(false)
const scopePath = ref<string[]>([])
const scopeCrumbs = computed(() => {
  let current = rootDocument.value; const crumbs: BusinessFlowNode[] = []
  for (const id of scopePath.value) { const node = current.nodes.find(n => n.id === id); if (!node?.loop) break; crumbs.push(node); current = node.loop.body }
  return crumbs
})
const scopeKey = computed(() => scopeCrumbs.value.map(node => node.id).join('/'))
watch(scopeKey, () => { nodeQuery.value = ''; if (scopePath.value.length !== scopeCrumbs.value.length) scopePath.value = scopeCrumbs.value.map(node => node.id) })
const document = computed<BusinessFlowDocument>({ get: () => scopeCrumbs.value.at(-1)?.loop?.body ?? rootDocument.value, set: value => { const parent = scopeCrumbs.value.at(-1); if (parent?.loop) parent.loop.body = value; else rootDocument.value = value } })
const listedNodes = computed(() => document.value.nodes.filter(node => matchesNode(node, nodeQuery.value, !!props.component, actionSubjects.value)).map(node => ({ node, ...nodePresentation(node, !!props.component, actionSubjects.value) })))
const jsonOpen = ref(false), jsonText = ref(''), jsonError = ref('')
const decisionTableOpen = ref(false), tableDraft = ref<DecisionTableDefinition>(), tableError = ref('')
const tableValidation = computed(() => tableDraft.value ? validateDecisionTable(tableDraft.value) : null)
function openDecisionTable() {
  if (!props.component || !editable.value || busy.value) return
  tableDraft.value = structuredClone(readDecisionTable(rootDocument.value) ?? emptyDecisionTable())
  tableError.value = ''
  decisionTableOpen.value = true
}
function applyDecisionTable() {
  if (!props.component || !editable.value || busy.value || !tableDraft.value || tableValidation.value) return
  try {
    rootDocument.value = parseFlowDocument(JSON.stringify(compileDecisionTable(rootDocument.value, tableDraft.value)), true)
    scopePath.value = []; clearSelection(); checkpoint(); tableError.value = ''; decisionTableOpen.value = false
  } catch (failure) {
    tableError.value = failure instanceof Error ? failure.message : '决策表无效，请检查字段和规则。'
  }
}
function openJson() { jsonText.value = JSON.stringify(rootDocument.value, null, 2); jsonError.value = ''; jsonOpen.value = true }
async function applyJson() {
  try { rootDocument.value = parseFlowDocument(jsonText.value, !!props.component); scopePath.value = []; clearSelection(); checkpoint(); jsonOpen.value = false }
  catch (e) { jsonError.value = e instanceof Error ? e.message : 'JSON 无效'; return }
  await loadReferencedContracts()
}
function enterLoop(id: string) { const node = document.value.nodes.find(n => n.id === id); if (!node?.loop) return; scopePath.value.push(id); clearSelection() }
function leaveScope(depth: number) { scopePath.value = scopePath.value.slice(0, depth); clearSelection() }
function patchLoop(patch: Partial<NonNullable<BusinessFlowNode['loop']>>) { if (activeNode.value?.loop) patchNode({ loop: { ...activeNode.value.loop, ...patch } }) }
function updateLoopInput(schema: FieldSchema) { if (!activeNode.value?.loop) return; patchLoop({ body: { ...activeNode.value.loop.body, inputSchema: schema } }); retainBindings(activeNode.value, schema) }
const loopSourceKey = computed(() => sources.value.find(s => JSON.stringify(s.binding) === JSON.stringify(activeNode.value?.loop?.source))?.key)
function setLoopSource(key: string) { const source = sources.value.find(s => s.key === key); if (source) patchLoop({ source: clone(source.binding) }) }
const whileSources = computed(() => activeNode.value?.loop ? fieldSources(activeNode.value.loop.body, activeNode.value.loop.body.nodes.find(n => n.kind === 'START')?.id ?? '', [], [], true).filter(s => s.binding.kind === 'INPUT') : [])
const componentPickerOpen = ref(false), componentPickerError = ref('')
let pendingComponent: { nodeId?: string; anchorId?: string; position?: NodePosition } | undefined
const serialize = () => JSON.stringify({ name: name.value, document: rootDocument.value, description: description.value, category: category.value })
const dirty = computed(() => !!draft.value && serialize() !== baseline.value)
function can(permission: string) {
  if (props.component) permission = permission === 'flow:publish' ? 'component:publish' : permission === 'flow:read' ? 'component:implementation:read' : 'component:edit'
  return user.hasPermission(permission) && !!draft.value && (user.session?.superAdmin || draft.value.permissions.includes(permission)) }
const editable = computed(() => can('flow:edit'))
const activeNode = computed(() => document.value.nodes.find(n => n.id === selected.value))
const publishDisabled = computed(() => busy.value || (props.component
  ? (!dirty.value && !!validation.value?.success && validation.value.version === publishedRuleVersion.value) || (dirty.value && !editable.value) || (!validation.value?.success && !can('flow:validate'))
  : dirty.value || !validation.value?.success || validation.value.version === publishedRuleVersion.value))
const shortcutError = ref(''), outputSourceKey = ref<string>()
watch(selected, () => { shortcutError.value = ''; outputSourceKey.value = undefined })
const componentVersions = computed(() => known.value.filter(c => c.code === activeNode.value?.componentCode))
const activeComponent = computed(() => activeNode.value?.kind === 'COMPONENT' ? componentVersions.value.find(c => c.version === activeNode.value?.componentVersion) : undefined)
const operationVersions = computed(() => knownOperations.value.filter(o => o.code === activeNode.value?.operationCode))
const activeOperation = computed(() => activeNode.value?.kind === 'DATA' ? operationVersions.value.find(o => o.version === activeNode.value?.operationVersion) : undefined)
const bindingSchema = computed(() => activeNode.value && ['END', 'HALT'].includes(activeNode.value.kind) ? document.value.outputSchema : activeNode.value && ['MAP', 'COLLECTION'].includes(activeNode.value.kind) ? activeNode.value.outputSchema : activeNode.value && loopKinds.includes(activeNode.value.kind) ? activeNode.value.loop?.body.inputSchema : activeNode.value && ['ATOMIC', 'SCRIPT'].includes(activeNode.value.kind) ? activeNode.value.inputSchema : activeNode.value?.kind === 'COMPONENT' ? activeComponent.value?.inputSchema : activeNode.value?.kind === 'DATA' ? activeOperation.value?.inputSchema : undefined)
const sources = computed(() => {
  const fields = fieldSources(document.value, selected.value ?? '', known.value, knownOperations.value, props.component)
  if (scopePath.value.length) fields.push({ key: 'INDEX::[]', label: '循环下标（从 0 开始）', schema: { type: 'integer' }, binding: { kind: 'INDEX', path: [] } })
  const parent = scopeCrumbs.value.at(-1)
  if (parent?.kind === 'ITERATOR' && parent.loop?.source) {
    const outer = scopeCrumbs.value.length > 1 ? scopeCrumbs.value.at(-2)!.loop!.body : rootDocument.value
    const source = fieldSources(outer, parent.id, known.value, knownOperations.value, true).find(s => JSON.stringify(s.binding) === JSON.stringify(parent.loop!.source))
    function addItem(schema: FieldSchema, path: string[] = [], label = '当前记录') { fields.push({ key: `ITEM::${JSON.stringify(path)}`, label, schema, binding: { kind: 'ITEM', path } }); Object.entries(schema.properties ?? {}).forEach(([key, child]) => addItem(child, [...path, key], `${label} / ${child.title || key}`)) }
    if (source?.schema.items) addItem(source.schema.items)
  }
  return fields
})
const canAdd = computed(() => editable.value && !busy.value && !selecting.value && !componentPickerOpen.value && allNodes(rootDocument.value).length < 198)
const destinations = computed(() => targetNodes(document.value, selected.value ?? ''))
const nextPorts = computed(() => activeNode.value ? nodePorts(activeNode.value).map(port => ({ value: port, label: port === 'TRUE' ? '满足条件时' : port === 'FALSE' ? '不满足条件时' : port === 'DEFAULT' ? '默认分支' : port === 'NEXT' ? activeNode.value?.kind === 'JUMP' ? '跳转目标' : '下一步' : port })) : [])
function setNext(port: string, target?: string) {
  if (activeNode.value && editable.value && !busy.value && setTarget(document.value, activeNode.value.id, port, target)) checkpoint()
}
function apply(row: FlowDraft) {
  const document = parseFlowDocument(JSON.stringify(row.document), !!props.component)
  draft.value = row; name.value = row.name; rootDocument.value = document; baseline.value = serialize(); history.value = [baseline.value]; historyIndex.value = 0; validation.value = row.validation; diagnostics.value = row.diagnostics
}
function checkpoint() {
  const state = serialize(); if (history.value[historyIndex.value] === state) return
  history.value = [...history.value.slice(0, historyIndex.value + 1), state].slice(-60); historyIndex.value = history.value.length - 1
  validation.value = null; diagnostics.value = []
}
function fromHistory() { const value = JSON.parse(history.value[historyIndex.value]!) as { name: string; document: BusinessFlowDocument; description: string; category: string }; name.value = value.name; rootDocument.value = value.document; description.value = value.description; category.value = value.category; validation.value = null; diagnostics.value = []; void loadReferencedContracts() }
function undo() { if (historyIndex.value > 0) { --historyIndex.value; fromHistory() } }
function redo() { if (historyIndex.value < history.value.length - 1) { ++historyIndex.value; fromHistory() } }
function replaceDocument(value: BusinessFlowDocument) { if (!editable.value || busy.value) return; document.value = value; checkpoint() }
function retainBindings(node: BusinessFlowNode, schema: FieldSchema) { node.inputs = Object.fromEntries(Object.entries(node.inputs ?? {}).filter(([key]) => Object.hasOwn(schema.properties ?? {}, key))) }
function patchNode(patch: Partial<BusinessFlowNode>) {
  if (!activeNode.value || !editable.value || busy.value) return
  Object.assign(activeNode.value, patch)
  if (patch.inputSchema) retainBindings(activeNode.value, patch.inputSchema)
  if (patch.outputSchema && ['MAP', 'COLLECTION'].includes(activeNode.value.kind)) retainBindings(activeNode.value, patch.outputSchema)
  if (patch.componentVersion && activeComponent.value) retainBindings(activeNode.value, activeComponent.value.inputSchema)
  if (patch.operationVersion && activeOperation.value) retainBindings(activeNode.value, activeOperation.value.inputSchema)
  checkpoint()
}
function updateSchema(key: 'inputSchema' | 'outputSchema', schema: FieldSchema) {
  document.value[key] = schema
  if (key === 'outputSchema') document.value.nodes.filter(n => n.kind === 'END').forEach(n => retainBindings(n, schema))
  checkpoint()
}
function setBinding(key: string, binding?: FlowBinding) { const inputs = { ...activeNode.value!.inputs }; if (binding) inputs[key] = binding; else delete inputs[key]; patchNode({ inputs }) }
function exposeInput(key: string) {
  if (!props.component || scopePath.value.length || !activeNode.value || !bindingSchema.value || !editable.value || busy.value) return
  shortcutError.value = ''
  try { exposeComponentInput(document.value, activeNode.value, bindingSchema.value, key); checkpoint() }
  catch (e) { shortcutError.value = e instanceof Error ? e.message : '无法设置组件输入。' }
}
function addSelectedOutput() {
  const source = sources.value.find(s => s.key === outputSourceKey.value)
  if (!source || !activeNode.value || !editable.value || busy.value) return
  shortcutError.value = ''
  try { addOutputField(document.value, activeNode.value, source); outputSourceKey.value = undefined; checkpoint() }
  catch (e) { shortcutError.value = e instanceof Error ? e.message : '无法添加输出字段。' }
}
function select(id: string) {
  selectedEdge.value = undefined
  function find(doc: BusinessFlowDocument, path: string[]): string[] | undefined { if (doc.nodes.some(n => n.id === id)) return path; for (const node of doc.nodes) if (node.loop) { const found = find(node.loop.body, [...path, node.id]); if (found) return found } }
  const path = find(rootDocument.value, []); if (path) scopePath.value = path
  selected.value = id
}
function clearSelection() { selected.value = undefined; selectedEdge.value = undefined }
function toggleMarked(id: string) {
  const node = document.value.nodes.find(n => n.id === id)
  if (!node || ['START', 'END'].includes(node.kind)) return
  marked.value = marked.value.includes(id) ? marked.value.filter(value => value !== id) : [...marked.value, id]
}
async function extracted(result: api.ExtractionResult) {
  extractionOpen.value = false; selecting.value = false; marked.value = []
  await run('extraction', async () => {
    const previous = history.value.slice(0, historyIndex.value + 1)
    apply(await api.fetchFlow(props.id)); history.value = [...previous, baseline.value].slice(-60); historyIndex.value = history.value.length - 1
    selected.value = result.callNodeId; await loadReferencedContracts(); emit('saved'); ElMessage.success(`组件 v${result.version} 已发布，原片段已替换`)
  })
}
function selectEdge(id: string) { selected.value = undefined; selectedEdge.value = id }
function addTemplate(template: NodeTemplate, position?: NodePosition) {
  const allowed = props.component ? [...stepKinds, ...controlKinds, 'COLLECTION', 'ATOMIC', 'SCRIPT', 'SWITCH', 'HALT', ...loopKinds, ...scopePath.value.length ? ['BREAK'] : []] : [...stepKinds, ...controlKinds]
  if (!canAdd.value || !allowed.includes(template.kind)) return
  if (template.kind === 'COMPONENT') { openComponentPicker(undefined, position); return }
  const id = insertNode(document.value, template.kind, selected.value, position, rootDocument.value)
  const node = document.value.nodes.find(n => n.id === id)!
  const { kind, name: title, capability, config, inputSchema, outputSchema, script } = template
  Object.assign(node, { kind, name: title ?? nodeLabels[kind], capability, config: clone(config ?? {}), inputSchema: inputSchema && clone(inputSchema), outputSchema: outputSchema ? clone(outputSchema) : node.outputSchema, script })
  select(id); checkpoint()
}
function openComponentPicker(nodeId?: string, position?: NodePosition) {
  if (!editable.value || busy.value || selecting.value) return
  pendingComponent = { nodeId, anchorId: selected.value, position }; componentPickerError.value = ''; componentPickerOpen.value = true
}
async function chooseComponent(component: BusinessComponent) {
  const pending = pendingComponent
  if (!pending || !editable.value || busy.value) return
  busy.value = true; componentPickerError.value = ''
  try {
    const contract = await fetchBusinessComponentContract(component.code, component.version)
    if (!componentPickerOpen.value || pendingComponent !== pending || !editable.value) return
    if (!user.session?.superAdmin && !contract.permissions.includes('component:use')) throw new Error('此组件已不可使用，请重新选择。')
    remember([contract])
    if (pending.nodeId) {
      const node = document.value.nodes.find(n => n.id === pending.nodeId)
      if (!node || node.kind !== 'COMPONENT') throw new Error('步骤已变化，请关闭弹窗后重新选择。')
      select(node.id)
      if (node.componentCode === contract.code && node.componentVersion) {
        if (node.componentVersion !== contract.version) patchNode({ componentVersion: contract.version })
      } else {
        const oldName = known.value.find(c => c.code === node.componentCode && c.version === node.componentVersion)?.name
        if (node.name === nodeLabels.COMPONENT || node.name === oldName) node.name = contract.name
        node.componentCode = contract.code; node.componentVersion = contract.version; node.inputs = {}; checkpoint()
      }
    } else {
      if (document.value.nodes.length >= 200) throw new Error('最多添加 200 个节点。')
      const id = insertNode(document.value, 'COMPONENT', pending.anchorId, pending.position, rootDocument.value)
      Object.assign(document.value.nodes.find(n => n.id === id)!, { name: contract.name, componentCode: contract.code, componentVersion: contract.version })
      select(id); checkpoint()
    }
    componentPickerOpen.value = false
  } catch (failure) {
    if (componentPickerOpen.value && pendingComponent === pending) componentPickerError.value = isAxiosError(failure)
      ? [403, 404].includes(failure.response?.status ?? 0) ? '此组件已不可使用，请重新选择。' : '组件加载失败，请检查网络后重试。'
      : failure instanceof Error ? failure.message : '组件加载失败，请重试。'
  }
  finally { busy.value = false }
}
watch(componentPickerOpen, open => { if (!open) pendingComponent = undefined })
function copyNode() {
  if (!activeNode.value || !canAdd.value) return
  const original = clone(activeNode.value), id = insertNode(document.value, original.kind, original.id, undefined, rootDocument.value)
  const node = document.value.nodes.find(n => n.id === id)!
  Object.assign(node, original, { id, name: original.name + '副本', x: node.x, y: node.y }); select(id); checkpoint()
}
function removeNode() {
  if (!activeNode.value || !editable.value || busy.value || ['START', 'END'].includes(activeNode.value.kind)) return
  const id = activeNode.value.id
  document.value.edges = document.value.edges.filter(e => e.source !== id && e.target !== id)
  document.value.nodes = document.value.nodes.filter(n => n.id !== id); selected.value = undefined; checkpoint()
}
function removeSelection() {
  if (!editable.value || busy.value || selecting.value || componentPickerOpen.value) return
  if (!selectedEdge.value) { removeNode(); return }
  document.value.edges = document.value.edges.filter(e => e.id !== selectedEdge.value)
  selectedEdge.value = undefined; selected.value = undefined; checkpoint()
}
function nodeName(id: string) { return allNodes(rootDocument.value).find(n => n.id === id)?.name || '未知步骤' }
function selectComponentVersion(version: number) {
  const current = activeComponent.value, nodeId = activeNode.value?.id
  if (!current || !nodeId || current.version === version) return
  patchNode({ componentVersion: version })
}
function loadReferencedContracts() { return loadContracts(rootDocument.value) }
let operationSearchSeq = 0
async function searchOperations(keyword: string, current = 1) {
  if (!user.hasPermission('datasource:read')) return
  const seq = ++operationSearchSeq; operationsLoading.value = true; operationError.value = ''; operationQuery.value = keyword.trim()
  if (current === 1) { operationCatalog.value = []; operationsHaveMore.value = false }
  try {
    const page = await fetchOperations({ keyword: operationQuery.value, current })
    if (seq !== operationSearchSeq) return
    const available = page.list.filter(o => user.session?.superAdmin || o.permissions.includes('datasource:use'))
    operationCatalog.value = current === 1 ? available : [...operationCatalog.value, ...available]
    operationPage.value = page.current; operationsHaveMore.value = page.current * page.size < page.total
    rememberOperations(page.list)
  }
  catch { if (seq === operationSearchSeq) operationError.value = '数据操作加载失败，请重新展开下拉列表重试。' }
  finally { if (seq === operationSearchSeq) operationsLoading.value = false }
}
async function selectOperation(code: string) {
  const operation = operationCatalog.value.find(o => o.code === code); if (!operation) return
  patchNode({ operationCode: code, operationVersion: operation.version, inputs: {} }); await loadOperationVersions(operation)
}
watch(() => activeOperation.value?.id, () => { if (activeOperation.value) void loadOperationVersions(activeOperation.value) })
watch(() => activeComponent.value?.id, () => { if (activeComponent.value) void loadComponentVersions(activeComponent.value) })
async function run(task: string, operation: () => Promise<void>) {
  if (busy.value) return; busy.value = true; action.value = task; error.value = ''
  try { await operation() } catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '操作失败，请重试；发生保存冲突时请先保留当前配置。' }
  finally { busy.value = false; action.value = '' }
}
async function save() {
  if (!editable.value) return
  await run('save', async () => { await persistDraft(); ElMessage.success('草稿已保存') })
}
async function persistDraft() {
  if (!editable.value) throw new Error('没有保存当前草稿的权限。')
  if (!name.value.trim()) throw new Error(`请填写${subject}名称。`)
  if (props.component) await componentApi.saveComponentDraft(props.id, { ...componentDraft.value!.draft, name: name.value, description: description.value, category: category.value, document: rootDocument.value, revision: componentDraft.value!.revision })
  else await api.saveFlow(props.id, name.value, draft.value!.revision, rootDocument.value)
  await reload(); emit('saved')
}
async function validateSaved() {
  validation.value = props.component ? await componentApi.validateComponentRules(props.id, componentDraft.value!.revision) : await api.validateFlow(props.id, draft.value!.revision)
  diagnostics.value = validation.value.diagnostics
}
async function validate() {
  if ((!props.component && dirty.value) || !can('flow:validate')) return
  await run('validate', async () => { if (dirty.value) await persistDraft(); await validateSaved() })
}
async function publish() {
  if (publishDisabled.value || !can('flow:publish')) return
  await run('publish', async () => {
    if (props.component) {
      if (dirty.value) await persistDraft()
      if (!validation.value?.success) {
        if (!can('flow:validate')) throw new Error('当前草稿尚未校验，请联系有编辑权限的人员校验。')
        await validateSaved()
      }
      if (!validation.value?.success) { error.value = '校验未通过，请根据下方提示调整节点后重新发布。'; return }
      if (validation.value.version === publishedRuleVersion.value) { ElMessage.info('当前组件已发布'); return }
      await componentApi.publishBusinessComponent(props.id, componentDraft.value!.revision, validation.value.compiledHash!)
    } else await api.publishFlow(props.id, validation.value!)
    await reload(); ElMessage.success(`${subject}已发布`); emit('saved')
  })
}
async function openSamples(regression: boolean) {
  if (!can('flow:debug') || (!props.component && dirty.value)) return
  await run('preview', async () => {
    if (dirty.value) await persistDraft()
    if (regression) regressionOpen.value = true; else previewOpen.value = true
  })
}
function editorCommand(command: string) {
  if (busy.value) return
  if (command === 'json') openJson()
  else if (command === 'versions') void loadVersions()
  else if (command === 'validate') void validate()
  else if (command === 'regression') void openSamples(true)
}
async function loadVersions() { await run('versions', async () => {
  const [versionRows, deploymentRows] = await Promise.all([
    props.component ? componentApi.fetchComponentRuleVersions(props.id) : api.fetchFlowVersions(props.id),
    props.component ? Promise.resolve([] as api.FlowDeployment[]) : api.fetchFlowDeployments(props.id)
  ])
  versions.value = versionRows
  deployments.value = deploymentRows
  const productionVersion = deployments.value.find(row => row.code === 'production')?.version
  baselineVersion.value = productionVersion ?? versions.value[1]?.version
  candidateVersion.value = versions.value[0]?.version
  referenceVersion.value = publishedRuleVersion.value ?? versions.value[0]?.version
  versionDiff.value = undefined; versionComparison.value = undefined
  shadowReport.value = undefined
  componentReferences.value = []; componentReferencesError.value = ''
  versionsOpen.value = true
  if (props.component && referenceVersion.value) await loadComponentReferences()
}) }
async function compareVersions() {
  if (!baselineVersion.value || !candidateVersion.value || baselineVersion.value === candidateVersion.value) return
  await run('compare', async () => {
    const [diff, comparison] = await Promise.all([
      props.component
        ? componentApi.diffComponentRuleVersions(props.id, baselineVersion.value!, candidateVersion.value!)
        : api.diffFlowVersions(props.id, baselineVersion.value!, candidateVersion.value!),
      props.component
        ? componentApi.compareComponentRuleVersions(props.id, baselineVersion.value!, candidateVersion.value!)
        : api.compareFlowVersions(props.id, baselineVersion.value!, candidateVersion.value!)
    ])
    versionDiff.value = diff; versionComparison.value = comparison
  })
}
async function runShadow() {
  if (!candidateVersion.value || props.component || !can('flow:debug')) return
  await run('shadow', async () => { shadowReport.value = await api.shadowRunFlowVersion(props.id, candidateVersion.value!, shadowEnvironment.value) })
}
function shadowStatusLabel(status: FlowShadowReport['cases'][number]['status']) {
  return ({ COMPARED: '已比较', CANDIDATE_FAILED: '候选版执行失败', TRACE_DATA_UNAVAILABLE: '历史数据不可用', RECORDED_OUTPUT_UNAVAILABLE: '缺少可用录制结果', SENSITIVE_INPUT_REQUIRED: '候选版需要已移除的敏感输入', SENSITIVE_OUTPUT_REQUIRED: '候选版需要已移除的敏感录制输出', NOT_RUN: '超时后未执行' } as const)[status]
}
async function loadComponentReferences() {
  if (!props.component || !referenceVersion.value) return
  componentReferencesLoading.value = true; componentReferencesError.value = ''
  try { componentReferences.value = await componentApi.fetchComponentVersionReferences(props.id, referenceVersion.value) }
  catch (failure) { componentReferences.value = []; componentReferencesError.value = failure instanceof Error ? failure.message : '流程引用加载失败。' }
  finally { componentReferencesLoading.value = false }
}
const requestLeave = useUnsavedChangesGuard(() => dirty.value || busy.value, () => busy.value ? false : ElMessageBox.confirm('当前修改尚未保存，确认离开？', '未保存修改', { confirmButtonText: '离开', cancelButtonText: '继续编辑' }).then(() => true).catch(() => false))
async function close() { if (await requestLeave()) emit('close') }
function goDebug() {
  if (busy.value || !draft.value) return
  if (!publishedVersion.value) { ElMessage.warning('请先发布流程，再去试跑。'); return }
  void router.push({ path: '/engine/debug', query: { chainName: draft.value.code, flowId: props.id } })
}
async function restore(version: number) {
  if (!await ElMessageBox.confirm(`将 v${version} 恢复为草稿，当前未保存修改会被替换。`, '恢复历史版本', { confirmButtonText: '恢复草稿', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  await run('restore', async () => { if (props.component) await componentApi.restoreComponentRules(props.id, version, componentDraft.value!.revision); else await api.restoreFlow(props.id, version, draft.value!.revision); await reload(); versionsOpen.value = false; emit('saved') })
}
async function reload() {
  if (!props.component) apply(await api.fetchFlow(props.id))
  else {
    const row = await componentApi.fetchComponentDraft(props.id)
    componentDraft.value = row; description.value = row.draft.description; category.value = row.draft.category
    apply({ id: row.id, code: row.draft.code, name: row.draft.name, revision: row.rules.revision, documentHash: row.rules.documentHash,
      document: row.draft.document, diagnostics: row.rules.diagnostics, validation: row.rules.validation, publishedVersion: row.publishedVersion, permissions: row.permissions })
  }
  await loadReferencedContracts()
}
onMounted(async () => {
  loading.value = true
  try { await reload(); await searchOperations(''); if (props.decisionTable) openDecisionTable() }
  catch { error.value = `${subject}加载失败，请返回列表后重试。` }
  finally { loading.value = false }
})
onBeforeUnmount(() => { operationSearchSeq++ })
</script>
<style scoped src="./flow-editor.css"></style>
