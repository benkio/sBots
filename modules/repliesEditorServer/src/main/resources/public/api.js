// Thin client for the replies editor server. `fetchFn` is injectable so the client can be tested without a network.
// Every call resolves to { value } or { error }; it never rejects.

export function createApi(fetchFn = (...args) => globalThis.fetch(...args)) {
  async function request(url, init) {
    try {
      const resp = await fetchFn(url, init)
      const body = await resp.text()
      if (!resp.ok) return { error: `HTTP ${resp.status}: ${body}` }
      try {
        return { value: JSON.parse(body) }
      } catch (e) {
        return { error: e.message }
      }
    } catch (e) {
      return { error: e.message }
    }
  }

  const getJson = (url) => request(url)
  const postJson = (url, json) =>
    request(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(json) })

  const bot = (botId) => `/api/bot/${encodeURIComponent(botId)}`

  return {
    getBots: () => getJson('/api/bots'),
    getAllowedFiles: (botId) => getJson(`${bot(botId)}/allowed-files`),
    getChunk: (botId, offset, limit) => getJson(`${bot(botId)}/replies-chunk?offset=${offset}&limit=${limit}`),
    getFilteredChunk: (botId, offset, limit, message) =>
      postJson(`${bot(botId)}/replies-filter-chunk?offset=${offset}&limit=${limit}`, { message }),
    reload: (botId) => postJson(`${bot(botId)}/reload`, {}),
    commit: (botId) => postJson(`${bot(botId)}/replies/commit`, {}),
    update: (botId, index, value) => postJson(`${bot(botId)}/replies/update`, { index, value }),
    insert: (botId, index, value) => postJson(`${bot(botId)}/replies/insert`, { index, value }),
    remove: (botId, index) => postJson(`${bot(botId)}/replies/delete`, { index }),
  }
}

// Validates the shape of a replies chunk: { total, offset, items: [{ index, value }] }.
export function decodeChunk(json) {
  const ok =
    Number.isInteger(json?.total) &&
    Number.isInteger(json?.offset) &&
    Array.isArray(json?.items) &&
    json.items.every((i) => Number.isInteger(i?.index) && 'value' in i)
  return ok ? { value: json } : { error: 'unexpected replies chunk shape' }
}

export function decodeBots(json) {
  const ok = Array.isArray(json) && json.every((b) => typeof b?.botId === 'string' && typeof b?.botName === 'string')
  return ok ? { value: json } : { error: 'unexpected bots shape' }
}
