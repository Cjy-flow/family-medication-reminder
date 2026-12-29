import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { compileScript, parse } from 'vue/compiler-sfc'
import { transformWithEsbuild } from 'vite'
import * as vue from 'vue'

// 编译真实页面和 API，只替换网络、弹窗与生命周期，避免模拟真实登录。
async function loadModule(script, deps) {
  const { code } = await transformWithEsbuild(script, 'leaflet.js', { format: 'cjs' })
  const module = { exports: {} }
  new Function('module', 'require', code)(module, key => deps[key] || {})
  return module.exports
}

async function setup(request, demo = false) {
  const api = await loadModule(await readFile(new URL('../src/api/admin.js', import.meta.url), 'utf8'), {
    './request': { request }
  })
  const filename = 'AdminLeafletListView.vue'
  const source = await readFile(new URL('../src/views/admin/' + filename, import.meta.url), 'utf8')
  const { descriptor } = parse(source, { filename })
  const script = compileScript(descriptor, { id: 'leaflet' })
  let mount, successes = 0
  const component = await loadModule(script.content, {
    vue: { ...vue, onMounted: fn => { mount = fn } },
    vant: { showConfirmDialog: async () => {}, showSuccessToast: () => { successes++ } },
    '../../api/request': { isDemoAccountSession: () => demo },
    '../../api/admin': api
  })
  const page = component.default.setup({}, { expose() {} })
  await mount()
  return { page, successes: () => successes }
}

test('说明书管理按药品加载，新增、编辑、发布与下架只调用真实管理接口', async () => {
  const calls = []
  const { page, successes } = await setup(async (config, fallback) => {
    if (config.url === '/admin/medicines') return [{ id: 'a' }, { id: 'b' }]
    assert.equal(fallback, undefined)
    calls.push(config)
    return []
  })
  assert.equal(calls[0].url, '/admin/medicines/a/leaflets')
  page.selected.value = 'b'
  await page.load()
  const data = { title: '来源', versionLabel: 'v1', content: '正文' }
  page.editor.value = data
  await page.save()
  const row = { ...data, id: 'item', status: 'DRAFT' }
  page.editor.value = row
  await page.save()
  await page.change(row, 'PUBLISHED')
  await page.change(row, 'RETIRED')
  assert.equal(successes(), 4)
  assert.deepEqual(calls.filter(c => c.method !== 'get'), [
    { method: 'post', url: '/admin/medicines/b/leaflets', data },
    { method: 'put', url: '/admin/leaflets/item', data },
    { method: 'post', url: '/admin/leaflets/item/status', data: { status: 'PUBLISHED' } },
    { method: 'post', url: '/admin/leaflets/item/status', data: { status: 'RETIRED' } }
  ])
})

test('版本冲突保留输入，重复提交不重复请求，不提示成功', async () => {
  let writes = 0
  const { page, successes } = await setup(async config => {
    if (config.url === '/admin/medicines') return [{ id: 'a' }]
    if (config.method === 'get') return []
    writes++
    throw new Error('409')
  })
  page.editor.value = { title: '来源', versionLabel: 'v1', content: '正文' }
  await Promise.all([page.save(), page.save()])
  assert.equal(writes, 1)
  assert.equal(successes(), 0)
  assert.equal(page.editor.value.content, '正文')
})

test('本地演示账号不上传虚构数据，不发起真实审核请求', async () => {
  let calls = 0
  const { page, successes } = await setup(async () => { calls++ }, true)
  assert.equal(page.failed.value, true)
  assert.equal(calls, 0)
  assert.equal(successes(), 0)
})
