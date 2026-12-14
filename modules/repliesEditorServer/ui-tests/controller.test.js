import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createController } from '../src/main/resources/public/controller.js'

const textEntry = (text) => ({
  trigger: { TextTrigger: { triggers: [{ StringTextTriggerValue: text }] } },
  reply: { TextReply: { text: [text], replyToMessage: false } },
  matcher: 'ContainsOnce',
})
const chunkOf = (offset, total, values) => ({
  value: { total, offset, items: values.map((value, i) => ({ index: offset + i, value })) },
})

// A fake API: every call is recorded and answered from `overrides`, falling back to an empty success.
function fakeApi(overrides = {}) {
  const calls = []
  const api = new Proxy({}, {
    get: (_, name) => async (...args) => {
      calls.push([name, ...args])
      return (overrides[name] ?? (() => ({ value: {} })))(...args)
    },
  })
  return { api, calls }
}

async function selected(overrides, values = [textEntry('a'), textEntry('b')]) {
  const { api, calls } = fakeApi({
    getAllowedFiles: () => ({ value: ['f.mp3'] }),
    getChunk: (_, offset) => chunkOf(offset, values.length, values),
    ...overrides,
  })
  const ctrl = createController(api)
  await ctrl.selectBot('bot')
  calls.length = 0
  return { ctrl, calls }
}

test('init loads the bots, and reports a failure in the status', async () => {
  const ok = createController(fakeApi({ getBots: () => ({ value: [{ botId: 'a', botName: 'A' }] }) }).api)
  await ok.init()
  assert.deepEqual(ok.getState().bots, [{ botId: 'a', botName: 'A' }])
  assert.equal(ok.getState().status, null)

  const bad = createController(fakeApi({ getBots: () => ({ error: 'down' }) }).api)
  await bad.init()
  assert.equal(bad.getState().status, 'Failed to load bots: down')
})

test('selectBot loads the allowed files and the first page', async () => {
  const { ctrl } = await selected({})
  const s = ctrl.getState()
  assert.deepEqual(s.allowedFiles, ['f.mp3'])
  assert.deepEqual(s.entries.map((e) => e.index), [0, 1])
  assert.equal(s.total, 2)
  assert.equal(s.entries[0].editable.replies[0].value, 'a')
  assert.equal(s.status, null)
  assert.equal(s.loading, false)
})

test('a response for a bot that is no longer selected is ignored', async () => {
  let release
  const gate = new Promise((r) => { release = r })
  const { api } = fakeApi({
    getAllowedFiles: async () => { await gate; return { value: [] } },
    getChunk: () => chunkOf(0, 1, [textEntry('stale')]),
  })
  const ctrl = createController(api)
  const first = ctrl.selectBot('one')
  await ctrl.selectBot(null)
  release()
  await first
  assert.deepEqual(ctrl.getState().entries, [])
})

test('an active filter uses the filter endpoint and goes back to page 1', async () => {
  const { ctrl, calls } = await selected({ getFilteredChunk: () => chunkOf(0, 1, [textEntry('a')]) })
  await ctrl.setFilterText(' a ')
  assert.deepEqual(calls.at(-1), ['getFilteredChunk', 'bot', 0, 60, 'a'])
  assert.equal(ctrl.getState().total, 1)
})

test('paging moves forward and back within bounds and the page size resets to the first page', async () => {
  const { ctrl, calls } = await selected({ getChunk: (_, offset) => chunkOf(offset, 5, [textEntry('x')]) })
  await ctrl.setPageSize(2)
  assert.equal(ctrl.getState().currentPage, 1)
  await ctrl.requestNextPage()
  assert.equal(ctrl.getState().currentPage, 2)
  assert.deepEqual(calls.at(-1), ['getChunk', 'bot', 2, 2])
  await ctrl.requestNextPage()
  await ctrl.requestNextPage()
  assert.equal(ctrl.getState().currentPage, 3)
  await ctrl.requestPrevPage()
  await ctrl.requestPrevPage()
  await ctrl.requestPrevPage()
  assert.equal(ctrl.getState().currentPage, 1)
})

test('a page past the end steps back one page', async () => {
  const { ctrl } = await selected({
    getChunk: (_, offset) => (offset >= 4 ? chunkOf(offset, 4, []) : chunkOf(offset, 4, [textEntry('x')])),
  })
  await ctrl.setPageSize(2)
  await ctrl.requestNextPage()
  await ctrl.requestNextPage()
  assert.equal(ctrl.getState().currentPage, 2)
})

test('editing a reply updates the local entry, marks it dirty and persists it', async () => {
  const { ctrl, calls } = await selected({})
  await ctrl.setReplyItemValue(0, 0, 'changed')
  const s = ctrl.getState()
  assert.equal(s.entries[0].editable.replies[0].value, 'changed')
  assert.equal(s.dirty, true)
  const [name, botId, index, value] = calls.at(-1)
  assert.deepEqual([name, botId, index], ['update', 'bot', 0])
  assert.deepEqual(value.reply.TextReply.text, ['changed'])
})

test('an edit that cannot be built is kept locally and reported, not sent', async () => {
  const { ctrl, calls } = await selected({})
  await ctrl.setTriggerKind(0, 0, 'regex')
  await ctrl.setTriggerRegexLength(0, 0, null)
  assert.equal(ctrl.getState().status, 'Invalid entry #1: Regex trigger \'a\' is missing regexLength')
  assert.equal(calls.filter(([n]) => n === 'update').length, 1)
})

test('editing while filtering reloads the page, editing without a filter does not', async () => {
  const { ctrl, calls } = await selected({ getFilteredChunk: () => chunkOf(0, 1, [textEntry('a')]) })
  await ctrl.setReplyItemValue(0, 0, 'x')
  assert.equal(calls.filter(([n]) => n === 'getChunk').length, 0)
  await ctrl.setFilterText('a')
  calls.length = 0
  await ctrl.setReplyItemValue(0, 0, 'y')
  assert.deepEqual(calls.map(([n]) => n), ['update', 'getFilteredChunk'])
})

test('adding a reply inserts at the top of the current page and reloads it', async () => {
  const { ctrl, calls } = await selected({ insert: () => ({ value: { total: 3 } }) })
  await ctrl.addNewReplyAtCurrentPageTop()
  const insert = calls.find(([n]) => n === 'insert')
  assert.deepEqual(insert.slice(1, 3), ['bot', 0])
  assert.deepEqual(insert[3].reply.MediaReply.mediaFiles[0].Mp3File.filepath, 'f.mp3')
  assert.equal(ctrl.getState().dirty, true)
  assert.equal(calls.at(-1)[0], 'getChunk')
})

test('delete marks dirty and reloads, and a failed delete only reports', async () => {
  const { ctrl, calls } = await selected({})
  await ctrl.deleteEntry(1)
  assert.deepEqual(calls.map(([n]) => n), ['remove', 'getChunk'])
  assert.equal(ctrl.getState().dirty, true)

  const failing = await selected({ remove: () => ({ error: 'nope' }) })
  await failing.ctrl.deleteEntry(1)
  assert.equal(failing.ctrl.getState().status, 'Delete failed: nope')
  assert.equal(failing.ctrl.getState().dirty, false)
})

test('commit clears the dirty flag only on success', async () => {
  const { ctrl } = await selected({})
  await ctrl.setReplyItemValue(0, 0, 'x')
  await ctrl.commit()
  assert.equal(ctrl.getState().dirty, false)
  assert.equal(ctrl.getState().status, 'Saved.')

  const failing = await selected({ commit: () => ({ error: 'disk' }) })
  await failing.ctrl.setReplyItemValue(0, 0, 'x')
  await failing.ctrl.commit()
  assert.equal(failing.ctrl.getState().dirty, true)
  assert.equal(failing.ctrl.getState().status, 'Save failed: disk')
})

test('entries the editor cannot represent are listed as non-editable and ignore edits', async () => {
  const { ctrl, calls } = await selected({}, [{ odd: true }])
  assert.equal(ctrl.getState().entries[0].editable, null)
  await ctrl.setReplyItemValue(0, 0, 'x')
  assert.equal(calls.length, 0)
  assert.equal(ctrl.getState().dirty, false)
})

test('subscribers are notified of state changes until they unsubscribe', async () => {
  const ctrl = createController(fakeApi().api)
  const seen = []
  const unsubscribe = ctrl.subscribe((s) => seen.push(s.filtersOpen))
  ctrl.toggleFilters()
  unsubscribe()
  ctrl.toggleFilters()
  assert.deepEqual(seen, [true])
})
