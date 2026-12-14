import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createApi, decodeBots, decodeChunk } from '../src/main/resources/public/api.js'

const reply = (status, body) => ({ ok: status >= 200 && status < 300, status, text: async () => body })

test('getBots returns parsed JSON on success', async () => {
  const api = createApi(async (url) => (url === '/api/bots' ? reply(200, '[{"botId":"a","botName":"A"}]') : reply(404, '')))
  assert.deepEqual(await api.getBots(), { value: [{ botId: 'a', botName: 'A' }] })
})

test('HTTP errors, invalid JSON and network failures resolve to { error }', async () => {
  assert.equal((await createApi(async () => reply(500, 'boom')).getBots()).error, 'HTTP 500: boom')
  assert.ok((await createApi(async () => reply(200, 'not json')).getBots()).error)
  assert.equal((await createApi(async () => { throw new Error('offline') }).getBots()).error, 'offline')
})

test('endpoints build the expected urls and bodies', async () => {
  const calls = []
  const api = createApi(async (url, init) => {
    calls.push({ url, init })
    return reply(200, '{}')
  })
  await api.getChunk('b', 60, 30)
  await api.getFilteredChunk('b', 0, 60, 'hi')
  await api.update('b', 3, { x: 1 })
  await api.remove('b', 4)
  assert.equal(calls[0].url, '/api/bot/b/replies-chunk?offset=60&limit=30')
  assert.equal(calls[1].url, '/api/bot/b/replies-filter-chunk?offset=0&limit=60')
  assert.deepEqual(JSON.parse(calls[1].init.body), { message: 'hi' })
  assert.equal(calls[1].init.method, 'POST')
  assert.equal(calls[1].init.headers['Content-Type'], 'application/json')
  assert.deepEqual(JSON.parse(calls[2].init.body), { index: 3, value: { x: 1 } })
  assert.deepEqual(JSON.parse(calls[3].init.body), { index: 4 })
})

test('decodeChunk and decodeBots validate the response shape', () => {
  const chunk = { total: 1, offset: 0, items: [{ index: 0, value: {} }] }
  assert.deepEqual(decodeChunk(chunk), { value: chunk })
  assert.ok(decodeChunk({ total: 'x', offset: 0, items: [] }).error)
  assert.ok(decodeChunk({ total: 1, offset: 0, items: [{ value: {} }] }).error)
  assert.deepEqual(decodeBots([{ botId: 'a', botName: 'A' }]).value.length, 1)
  assert.ok(decodeBots([{ botId: 1 }]).error)
})
