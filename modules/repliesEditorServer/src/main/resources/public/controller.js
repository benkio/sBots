// Editor state and actions, free of any DOM or UI-library code so it can be tested with a fake API.
// The UI subscribes to state snapshots; every state change replaces the snapshot.

import { decodeBots, decodeChunk } from './api.js'
import * as logic from './logic.js'
import { buildJsonFromEditable, extractEditableEntry } from './mapping.js'

const initialState = () => ({
  bots: [],
  selectedBotId: null,
  allowedFiles: [],
  entries: [], // [{ index, original, editable }]
  total: null,
  currentPage: 1,
  pageSize: logic.DEFAULT_PAGE_SIZE,
  loading: false,
  dirty: false,
  status: null,
  filtersOpen: false,
  filterText: '',
})

export function createController(api) {
  let state = initialState()
  let loadToken = 0
  const listeners = new Set()

  const set = (patch) => {
    state = { ...state, ...patch }
    listeners.forEach((l) => l(state))
  }
  const setStatus = (status) => set({ status })

  // A response only applies if the user has not switched bot or restarted the load since the request.
  const isCurrent = (token, botId) => loadToken === token && state.selectedBotId === botId
  const withBot = (f) => (state.selectedBotId === null ? undefined : f(state.selectedBotId))

  async function init() {
    setStatus('Loading bots…')
    const resp = await api.getBots()
    const bots = resp.error === undefined ? decodeBots(resp.value) : resp
    if (bots.error !== undefined) return setStatus(`Failed to load bots: ${bots.error}`)
    set({ bots: bots.value, status: null })
  }

  async function loadBot(botId) {
    loadToken += 1
    const token = loadToken
    set({
      status: `Loading ${botId}…`,
      dirty: false,
      entries: [],
      allowedFiles: [],
      total: null,
      currentPage: 1,
      loading: false,
    })
    const resp = await api.getAllowedFiles(botId)
    if (!isCurrent(token, botId)) return
    if (resp.error !== undefined) return setStatus(`Failed to load allowed files: ${resp.error}`)
    set({ allowedFiles: Array.isArray(resp.value) ? resp.value : [] })
    await loadPage(botId, 1)
  }

  async function loadPage(botId, page) {
    const token = loadToken
    const p = Math.max(1, page)
    const ps = Math.max(1, state.pageSize)
    const offset = logic.pageOffset(p, ps)
    const filter = state.filterText.trim()
    set({ loading: true })
    const raw =
      filter === '' ? await api.getChunk(botId, offset, ps) : await api.getFilteredChunk(botId, offset, ps, filter)
    const resp = raw.error === undefined ? decodeChunk(raw.value) : raw
    if (!isCurrent(token, botId)) return set({ loading: false })
    if (resp.error !== undefined) {
      setStatus(`Failed to load replies page: ${resp.error}`)
      return set({ loading: false })
    }
    const chunk = resp.value
    if (logic.pastLastPage(p, ps, chunk.items.length, chunk.total)) return loadPage(botId, p - 1)
    set({
      currentPage: p,
      total: chunk.total,
      entries: chunk.items.map((item) => ({
        index: item.index,
        original: item.value,
        editable: extractEditableEntry(item.value),
      })),
      status: null,
      loading: false,
    })
  }

  async function reloadSelectedBot() {
    return withBot(async (botId) => {
      const token = loadToken
      setStatus(`Reloading ${botId} from disk…`)
      const resp = await api.reload(botId)
      if (!isCurrent(token, botId)) return
      if (resp.error !== undefined) return setStatus(`Failed to reload bot: ${resp.error}`)
      await loadBot(botId)
    })
  }

  async function selectBot(botId) {
    set({ selectedBotId: botId })
    if (botId !== null) await loadBot(botId)
  }

  const toggleFilters = () => set({ filtersOpen: !state.filtersOpen })

  async function setFilterText(text) {
    set({ filterText: text, ...(state.selectedBotId === null ? {} : { currentPage: 1 }) })
    return withBot((botId) => loadPage(botId, 1))
  }

  async function requestPrevPage() {
    const page = Math.max(1, state.currentPage)
    if (page <= 1) return
    set({ currentPage: page - 1 })
    return withBot((botId) => loadPage(botId, page - 1))
  }

  async function requestNextPage() {
    const page = Math.max(1, state.currentPage)
    const tp = logic.totalPages(state.total, state.pageSize)
    if (tp !== 0 && page >= tp) return
    set({ currentPage: page + 1 })
    return withBot((botId) => loadPage(botId, page + 1))
  }

  async function setPageSize(pageSize) {
    set({ pageSize: Math.max(1, pageSize), currentPage: 1 })
    return withBot((botId) => loadPage(botId, 1))
  }

  async function commit() {
    return withBot(async (botId) => {
      setStatus('Saving…')
      const resp = await api.commit(botId)
      if (resp.error !== undefined) return setStatus(`Save failed: ${resp.error}`)
      set({ dirty: false, status: 'Saved.' })
    })
  }

  async function deleteEntry(entryIndex) {
    return withBot(async (botId) => {
      setStatus(`Deleting reply #${entryIndex + 1}…`)
      const resp = await api.remove(botId, entryIndex)
      if (resp.error !== undefined) return setStatus(`Delete failed: ${resp.error}`)
      set({ dirty: true })
      await loadPage(botId, state.currentPage)
    })
  }

  async function addNewReplyAtCurrentPageTop() {
    return withBot(async (botId) => {
      const built = buildJsonFromEditable(logic.newEntry(state.allowedFiles))
      if (built.error !== undefined) return setStatus(`Cannot add: ${built.error}`)
      setStatus('Adding reply…')
      const total = state.total ?? 0
      const page = Math.max(1, state.currentPage)
      const offset = logic.insertOffset(page, state.pageSize, total)
      const resp = await api.insert(botId, offset, built.value)
      if (resp.error !== undefined) return setStatus(`Add failed: ${resp.error}`)
      const newTotal = Number.isInteger(resp.value?.total) ? resp.value.total : (state.total ?? total + 1)
      set({ dirty: true, total: newTotal })
      await loadPage(botId, page)
    })
  }

  // Applies `edit` to the local entry, then persists it to the server.
  async function updateEditable(entryIndex, edit) {
    let updated = null
    const entries = state.entries.map((st) => {
      if (st.index !== entryIndex || st.editable === null) return st
      updated = edit(st.editable)
      return { ...st, editable: updated }
    })
    if (updated === null) return
    set({ entries, dirty: true })
    return withBot(async (botId) => {
      const built = buildJsonFromEditable(updated)
      if (built.error !== undefined) return setStatus(`Invalid entry #${entryIndex + 1}: ${built.error}`)
      const resp = await api.update(botId, entryIndex, built.value)
      if (resp.error !== undefined) return setStatus(`Update failed: ${resp.error}`)
      // With a filter active, an edit can change which entries match: refresh the page.
      if (state.filterText.trim() !== '') await loadPage(botId, state.currentPage)
    })
  }

  const edits = {
    setReplyItemValue: (e, r, v) => updateEditable(e, (x) => logic.setReplyItemValue(x, r, v)),
    addFileReplyItem: (e) => updateEditable(e, (x) => logic.addFileReplyItem(x, state.allowedFiles)),
    addTextReplyItem: (e) => updateEditable(e, logic.addTextReplyItem),
    removeReplyItem: (e, r) => updateEditable(e, (x) => logic.removeReplyItem(x, r)),
    addTrigger: (e) => updateEditable(e, logic.addTrigger),
    removeTrigger: (e, t) => updateEditable(e, (x) => logic.removeTrigger(x, t)),
    setTriggerKind: (e, t, k) => updateEditable(e, (x) => logic.setTriggerKind(x, t, k)),
    setTriggerValue: (e, t, v) => updateEditable(e, (x) => logic.setTriggerValue(x, t, v)),
    setTriggerRegexLength: (e, t, len) => updateEditable(e, (x) => logic.setTriggerRegexLength(x, t, len)),
  }

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    init,
    selectBot,
    reloadSelectedBot,
    toggleFilters,
    setFilterText,
    requestPrevPage,
    requestNextPage,
    setPageSize,
    commit,
    deleteEntry,
    addNewReplyAtCurrentPageTop,
    ...edits,
  }
}
