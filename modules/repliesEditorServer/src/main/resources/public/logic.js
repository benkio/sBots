// Pure helpers: pagination arithmetic and edits of an EditableEntry (see mapping.js).
// Every edit returns a new entry and never mutates its input.

export const DEFAULT_PAGE_SIZE = 60

// total is a number, or null while unknown.
export function totalPages(total, pageSize) {
  if (total === null || total === undefined) return 0
  const ps = Math.max(1, pageSize)
  return Math.max(1, Math.ceil(total / ps))
}

export function pageLabel(currentPage, total, pageSize) {
  const tp = totalPages(total, pageSize)
  return tp === 0 ? '' : `Page ${Math.max(1, currentPage)} / ${tp}`
}

export const canPrev = (currentPage) => currentPage > 1

export function canNext(currentPage, total, pageSize) {
  const tp = totalPages(total, pageSize)
  return tp > 0 && currentPage < tp
}

export const pageOffset = (page, pageSize) => (Math.max(1, page) - 1) * Math.max(1, pageSize)

// Where a new reply is inserted: the top of the current page, never past the end of the list.
export function insertOffset(page, pageSize, total) {
  return Math.max(0, Math.min(pageOffset(page, pageSize), total))
}

// True when the requested page is past the end of the list, so the caller should step back one page.
export function pastLastPage(page, pageSize, itemCount, total) {
  return itemCount === 0 && page > 1 && total > 0 && pageOffset(page, pageSize) >= total
}

export function parseIntOption(text) {
  return /^[+-]?\d+$/.test(text.trim()) ? Number.parseInt(text, 10) : null
}

const replaceAt = (items, idx, item) => items.map((x, i) => (i === idx ? item : x))
const removeAt = (items, idx) => items.filter((_, i) => i !== idx)
const hasKind = (replies, kind) => replies.some((r) => r.kind === kind)

export const plainTrigger = () => ({ kind: 'string', value: '', regexLength: null })

export function newEntry(allowedFiles) {
  const first = allowedFiles[0] ?? ''
  return {
    replies: first === '' ? [{ kind: 'text', value: '' }] : [{ kind: 'file', value: first }],
    triggers: [plainTrigger()],
    matcher: 'ContainsOnce',
  }
}

export function setReplyItemValue(entry, replyIdx, value) {
  const kind = entry.replies[replyIdx]?.kind ?? 'text'
  return { ...entry, replies: replaceAt(entry.replies, replyIdx, { kind, value }) }
}

// A reply holds either files or texts: adding the other kind replaces the existing items.
export function addFileReplyItem(entry, allowedFiles) {
  const next = { kind: 'file', value: allowedFiles[0] ?? '' }
  return { ...entry, replies: hasKind(entry.replies, 'text') ? [next] : [...entry.replies, next] }
}

export function addTextReplyItem(entry) {
  const next = { kind: 'text', value: '' }
  return { ...entry, replies: hasKind(entry.replies, 'file') ? [next] : [...entry.replies, next] }
}

export const removeReplyItem = (entry, replyIdx) => ({ ...entry, replies: removeAt(entry.replies, replyIdx) })

export const addTrigger = (entry) => ({ ...entry, triggers: [...entry.triggers, plainTrigger()] })

export const removeTrigger = (entry, triggerIdx) => ({ ...entry, triggers: removeAt(entry.triggers, triggerIdx) })

export function setTriggerKind(entry, triggerIdx, kind) {
  const old = entry.triggers[triggerIdx]
  if (old === undefined) return entry
  const next =
    kind === 'regex'
      ? { ...old, kind, regexLength: old.regexLength ?? old.value.length }
      : { ...old, kind: 'string', regexLength: null }
  return { ...entry, triggers: replaceAt(entry.triggers, triggerIdx, next) }
}

export function setTriggerValue(entry, triggerIdx, value) {
  const old = entry.triggers[triggerIdx]
  return old === undefined ? entry : { ...entry, triggers: replaceAt(entry.triggers, triggerIdx, { ...old, value }) }
}

export function setTriggerRegexLength(entry, triggerIdx, regexLength) {
  const old = entry.triggers[triggerIdx]
  return old === undefined
    ? entry
    : { ...entry, triggers: replaceAt(entry.triggers, triggerIdx, { ...old, regexLength }) }
}
