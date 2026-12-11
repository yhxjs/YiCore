/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'
import { mockAdministratorSession } from './helpers/auth-session'
import type { SessionInfo, SystemPermission, SystemRole, SystemUser } from '../src/api/system'

const ok = (data: unknown) => ({ code: 200, msg: 'ok', data })
async function setup(page: Page, session: SessionInfo = mockAdministratorSession()) {
  const state = {
    session, savedUser: null as Record<string, unknown> | null,
    savedRole: null as Record<string, unknown> | null,
    savedGrant: null as { path: string; permissions: string[] } | null,
    permissions: [
      { code: 'flow:read', name: '查看流程', category: 'flow' },
      { code: 'flow:edit', name: '编辑流程', category: 'flow' }
    ] as SystemPermission[],
    users: [{ id: '1', username: 'alice', displayName: '系统管理员', enabled: true,
      mustChangePassword: false, authzRevision: 1, revision: 1, roleIds: ['1'], tenantId: '1', tenantName: '平台空间' }] as SystemUser[],
    roles: [{ id: '3', code: 'BUSINESS', name: '业务配置者', description: '配置业务流程', enabled: true,
      revision: 1, permissions: ['flow:read'], tenantId: '1' }] as SystemRole[]
  }
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    const method = route.request().method()
    if (path === '/api/auth/status') return route.fulfill({ json: ok({ initialized: true, authenticated: true }) })
    if (path === '/api/auth/me') return route.fulfill({ json: ok(state.session) })
    if (path === '/api/auth/refresh') return route.fulfill({ json: ok(null) })
    if (path === '/api/system/tenants') return route.fulfill({ json: ok([
      { id: '1', code: 'PLATFORM', name: '平台空间', description: '', enabled: true, revision: 1, userCount: 1 }
    ]) })
    if (path === '/api/system/users' && method === 'POST') {
      state.savedUser = route.request().postDataJSON() as Record<string, unknown>
      state.users.push({ ...state.savedUser, id: '2', revision: 1, authzRevision: 1, mustChangePassword: true } as unknown as SystemUser)
      return route.fulfill({ json: ok('2') })
    }
    if (path === '/api/system/users') return route.fulfill({ json: ok({ list: state.users, total: state.users.length, current: 1, size: 20, pages: Math.ceil(state.users.length / 20) }) })
    if (path === '/api/system/roles/3' && method === 'PUT') {
      state.savedRole = route.request().postDataJSON() as Record<string, unknown>
      state.roles[0] = { ...state.roles[0], ...state.savedRole } as SystemRole
      return route.fulfill({ json: ok(null) })
    }
    if (path === '/api/system/roles') return route.fulfill({ json: ok({ list: state.roles, total: state.roles.length, current: 1, size: 20, pages: Math.ceil(state.roles.length / 20) }) })
    if (path === '/api/system/permissions') return route.fulfill({ json: ok(state.permissions) })
    if (path === '/api/system/roles/3/resource-grants') return route.fulfill({ json: ok([]) })
    if (path === '/api/system/resources') return route.fulfill({ json: ok({ list: [{ id: '11', name: '授权对象', type: new URL(route.request().url()).searchParams.get('type') }], total: 1, current: 1, size: 20, pages: 1 }) })
    if (path.startsWith('/api/system/roles/3/resource-grants/') && method === 'PUT') {
      state.savedGrant = { path, permissions: route.request().postDataJSON().permissions }
      return route.fulfill({ json: ok(null) })
    }
    if (path === '/api/system/permission-menus' || path === '/api/system/menus') return route.fulfill({ json: ok(mockAdministratorSession().menus) })
    if (path === '/api/engine/flows') return route.fulfill({ json: ok({ list: [], total: 0, current: 1, size: 20, pages: 0 }) })

    return route.fulfill({ status: 404, json: { code: 404, msg: '未定义的测试请求', data: null } })
  })
  return state
}

test('administrator creates a user with a role and sees the first-login requirement', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/system/users')
  await expect(page.getByRole('heading', { name: '用户管理' })).toBeVisible()
  await page.getByRole('button', { name: '新增用户', exact: true }).click()
  await page.getByLabel('登录名', { exact: true }).fill('business-user')
  await page.getByLabel('姓名', { exact: true }).fill('业务人员')
  await page.getByLabel('初始密码', { exact: true }).fill('Strong-Temp!2026')
  await page.getByRole('combobox', { name: '角色' }).press('ArrowDown')
  await page.getByRole('option', { name: '业务配置者' }).click()
  await page.getByLabel('姓名', { exact: true }).click()
  await page.getByRole('button', { name: '保存用户', exact: true }).click()
  await expect.poll(() => state.savedUser).toMatchObject({ username: 'business-user', roleIds: ['3'], enabled: true })
  await expect(page.getByText('业务人员', { exact: true })).toBeVisible()
  await expect(page.getByText('待改密', { exact: true })).toBeVisible()
  await expect(page.getByRole('dialog', { name: '新增用户' })).toBeHidden()
})

test('role permissions are selected through the menu tree and saved as permission codes', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/system/roles')
  await page.getByRole('button', { name: '编辑授权' }).click()
  const editLeaf = page.getByRole('treeitem').filter({ has: page.getByText('编辑流程', { exact: true }) }).last()
  await editLeaf.locator('.el-checkbox__inner').click()
  await page.getByRole('button', { name: '保存角色', exact: true }).click()
  await expect.poll(() => state.savedRole?.permissions).toEqual(['flow:read', 'flow:edit'])
})

test('a reader cannot create users and cannot enter a privileged route', async ({ page }) => {
  const session = mockAdministratorSession()
  session.superAdmin = false
  session.permissions = ['system:user:read']
  session.menus = session.menus.filter(menu => menu.componentKey === 'SystemUsers')
  await setup(page, session)
  await page.goto('/system/users')
  await expect(page.getByRole('heading', { name: '用户管理' })).toBeVisible()
  await expect(page.getByRole('button', { name: '新增用户', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
  await page.goto('/system/roles')
  await expect(page).toHaveURL(/\/forbidden$/)
})

test('revoking permissions removes access on the next navigation', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/system/users')
  await expect(page.getByRole('button', { name: '新增用户', exact: true })).toBeVisible()
  state.session = { ...state.session, superAdmin: false, permissions: [], menus: [], authzRevision: 2 }
  await page.goto('/system/users')
  await expect(page).toHaveURL(/\/forbidden$/)
  await expect(page.getByRole('button', { name: '新增用户', exact: true })).toHaveCount(0)
})

test('resource grants offer only operations belonging to the selected resource type', async ({ page }) => {
  const state = await setup(page)
  const codes = ['flow:read', 'flow:create', 'trace:read', 'metrics:read', 'job:read', 'component:use', 'script:read', 'connection:read', 'datasource:use', 'interaction:manage']
  state.permissions = codes.map(code => ({ code, name: code, category: code.split(':')[0]! }))
  state.roles[0]!.permissions = codes
  await page.goto('/system/grants')
  await page.getByRole('combobox', { name: '授权角色' }).press('ArrowDown')
  await page.getByRole('option', { name: '平台空间 · 业务配置者' }).click()
  await page.getByRole('button', { name: '新增资源授权' }).click()
  const drawer = page.getByRole('dialog', { name: '配置资源授权' })
  const types = [
    ['规则流程', 'FLOW', ['flow:read', 'trace:read', 'metrics:read', 'job:read']],
    ['脚本', 'SCRIPT', ['script:read']], ['业务组件', 'COMPONENT', ['component:use']],
    ['数据连接', 'CONNECTION', ['connection:read']], ['数据操作', 'OPERATION', ['datasource:use']],
    ['业务接入', 'CONSUMER', ['interaction:manage']]
  ] as const
  for (const [label, , expected] of types) {
    await drawer.getByRole('combobox').first().press('ArrowDown')
    await page.getByRole('option', { name: label, exact: true }).click()
    await expect.poll(() => drawer.getByRole('checkbox').evaluateAll(nodes => nodes.map(node => (node as HTMLInputElement).value).sort())).toEqual([...expected].sort())
  }
  await drawer.getByRole('combobox').first().press('ArrowDown')
  await page.getByRole('option', { name: '规则流程', exact: true }).click()
  await drawer.getByRole('combobox').nth(1).press('ArrowDown')
  await page.getByRole('option', { name: '授权对象 · 11' }).click()
  await drawer.getByText('flow:read', { exact: true }).click()
  await drawer.getByRole('button', { name: '保存授权' }).click()
  await expect.poll(() => state.savedGrant).toEqual({ path: '/api/system/roles/3/resource-grants/FLOW/11', permissions: ['flow:read'] })
})

const paged = (list: unknown[], total = list.length, current = 1, size = 20) => ({ list, total, current, size })
const sampleRole = (id: string, name: string) => ({ id, name, tenantId: '1', code: `ROLE_${id}`, permissions: ['flow:read'], revision: 1, enabled: true, description: '' })
test('role pages and remote selectors remain bounded and preserve chosen labels', async ({ page }) => {
  await setup(page)
  const requests: URLSearchParams[] = []
  await page.route('**/api/system/roles?**', route => {
    const params = new URL(route.request().url()).searchParams; requests.push(params)
    const list = params.get('ids') ? [sampleRole('60', '已有角色')] : params.get('keyword') ? [sampleRole('70', '搜索角色')] : [sampleRole(params.get('current') === '2' ? '21' : '1', params.get('current') === '2' ? '第二页角色' : '首页角色')]
    return route.fulfill({ json: ok(paged(list, params.get('ids') || params.get('keyword') ? 1 : 501, Number(params.get('current')), Number(params.get('size')))) })
  })
  await page.route('**/api/system/users?**', route => route.fulfill({ json: ok(paged([{ id: '8', tenantId: '1', tenantName: '平台空间', username: 'user8', displayName: '测试用户', enabled: true, roleIds: ['60'], revision: 1 }])) }))
  await page.goto('/system/roles')
  await expect(page.getByText('首页角色', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.getByText('第二页角色', { exact: true })).toBeVisible()
  expect(requests.at(-1)?.get('size')).toBe('20')
  await page.getByRole('textbox', { name: '搜索角色' }).fill('搜索'); await page.getByRole('textbox', { name: '搜索角色' }).press('Enter')
  await expect(page.getByText('搜索角色', { exact: true })).toBeVisible(); expect(requests.at(-1)?.get('current')).toBe('1')
  await page.goto('/system/users')
  await expect(page.getByText('已有角色', { exact: true })).toBeVisible()
  expect(requests.at(-1)?.get('ids')).toBe('60')
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '编辑用户' }), selector = drawer.getByRole('combobox', { name: '角色', exact: true })
  await expect(drawer.getByText('已有角色', { exact: true })).toBeVisible()
  await selector.fill('搜索')
  await page.getByRole('option', { name: '搜索角色', exact: true }).click(); await selector.press('Escape')
  await expect(drawer.getByText('已有角色', { exact: true })).toBeVisible(); await expect(drawer.getByText('搜索角色', { exact: true })).toBeVisible()
  expect(requests.at(-1)?.get('size')).toBe('50')
})
test('audit date inputs send explicit time ranges and reject ranges beyond 31 days', async ({ page }) => {
  await setup(page)
  const requests: URLSearchParams[] = []
  await page.route('**/api/system/audit?**', route => { requests.push(new URL(route.request().url()).searchParams); return route.fulfill({ json: ok(paged([])) }) })
  await page.goto('/system/audit'); await expect.poll(() => requests.length).toBe(1)
  expect(requests[0]!.get('from')).toMatch(/Z$/)
  await page.getByLabel('审计开始时间').fill('2026-01-01T12:00'); await page.getByLabel('审计结束时间').fill('2026-01-03T12:00')
  await page.getByRole('button', { name: '查询', exact: true }).click(); await expect.poll(() => requests.length).toBe(2)
  expect(new Date(requests[1]!.get('until')!).getTime() - new Date(requests[1]!.get('from')!).getTime()).toBe(2 * 86_400_000)
  await page.getByLabel('审计结束时间').fill('2026-03-03T12:00'); await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('每次最多查询 31 天'); expect(requests).toHaveLength(2)
})
