// Preact components (htm templates, Bootstrap classes). All behaviour lives in controller.js and logic.js.

import { html, useEffect, useState } from './preact-htm.js'
import { canNext, canPrev, pageLabel, parseIntOption } from './logic.js'

const PAGE_SIZES = [25, 50, 60, 100]

function TopBar({ s, ctrl }) {
  const noBot = s.selectedBotId === null
  return html`
    <div class="d-flex align-items-end gap-2 mb-3">
      <div class="flex-grow-1">
        <label class="form-label">Bot replies file</label>
        <select
          class="form-select"
          value=${s.selectedBotId ?? ''}
          onChange=${(e) => ctrl.selectBot(e.target.value === '' ? null : e.target.value)}
        >
          <option value="">-- select a bot --</option>
          ${s.bots.map((b) => html`<option key=${b.botId} value=${b.botId}>${b.botName} (${b.botId})</option>`)}
        </select>
      </div>
      <button class="btn btn-outline-secondary" onClick=${ctrl.reloadSelectedBot}>Reload</button>
      <button class="btn btn-outline-secondary" disabled=${noBot} onClick=${ctrl.toggleFilters}>Filters</button>
      <button
        class="btn btn-outline-secondary"
        disabled=${noBot || s.filterText.trim() !== ''}
        onClick=${ctrl.addNewReplyAtCurrentPageTop}
      >
        + reply
      </button>
      <button class="btn btn-primary" disabled=${noBot} onClick=${ctrl.commit}>
        ${s.dirty ? 'Save (unsaved)' : 'Save'}
      </button>
    </div>
  `
}

function FiltersPanel({ s, ctrl }) {
  if (!s.filtersOpen) return null
  return html`
    <div class="mb-3">
      <label class="form-label">Filter by message</label>
      <textarea
        class="form-control"
        rows="3"
        placeholder="Type a message to show only matching replies… (empty = no filter)"
        value=${s.filterText}
        onInput=${(e) => ctrl.setFilterText(e.target.value)}
      ></textarea>
      <div class="form-text">${s.loading ? 'Filtering…' : 'Filtering uses bot matching logic.'}</div>
    </div>
  `
}

const StatusBar = ({ status }) => (status === null ? null : html`<div class="alert alert-info py-2">${status}</div>`)

function PaginationBar({ s, ctrl }) {
  return html`
    <div class="d-flex align-items-center justify-content-between gap-2 my-3">
      <div class="btn-group">
        <button
          class="btn btn-outline-secondary btn-sm"
          disabled=${!canPrev(s.currentPage) || s.loading}
          onClick=${ctrl.requestPrevPage}
        >
          Prev
        </button>
        <button
          class="btn btn-outline-secondary btn-sm"
          disabled=${!canNext(s.currentPage, s.total, s.pageSize) || s.loading}
          onClick=${ctrl.requestNextPage}
        >
          Next
        </button>
      </div>
      <div class="text-muted small">${pageLabel(s.currentPage, s.total, s.pageSize)}</div>
      <div class="d-flex align-items-center gap-2">
        <label class="text-muted small mb-0">Page size</label>
        <select
          class="form-select form-select-sm"
          style="width: 6.5rem"
          value=${String(s.pageSize)}
          onChange=${(e) => ctrl.setPageSize(parseIntOption(e.target.value) ?? 60)}
        >
          ${PAGE_SIZES.map((n) => html`<option key=${n} value=${String(n)}>${n}</option>`)}
        </select>
      </div>
    </div>
  `
}

function ReplyItemRow({ entryIndex, replyIdx, item, allowedFiles, ctrl }) {
  const [optionsVisible, setOptionsVisible] = useState(false)
  const isFile = item.kind === 'file'
  const listId = `replies-${entryIndex}-${replyIdx}`
  // A large bot has thousands of allowed filenames: only build the option nodes once the field is focused.
  const options = !isFile || !optionsVisible ? [] : allowedFiles.includes(item.value) ? allowedFiles : [item.value, ...allowedFiles]
  return html`
    <div class="input-group input-group-sm mb-1">
      <input
        class="form-control"
        type="text"
        list=${isFile ? listId : undefined}
        placeholder=${isFile ? undefined : 'text reply'}
        value=${item.value}
        onFocus=${() => setOptionsVisible(true)}
        onInput=${(e) => ctrl.setReplyItemValue(entryIndex, replyIdx, e.target.value)}
      />
      ${isFile && html`<datalist id=${listId}>${options.map((o) => html`<option key=${o} value=${o}></option>`)}</datalist>`}
      <button class="btn btn-outline-danger" onClick=${() => ctrl.removeReplyItem(entryIndex, replyIdx)}>−</button>
    </div>
  `
}

function RepliesEditor({ entryIndex, replies, allowedFiles, ctrl }) {
  return html`
    <div>
      <div class="fw-semibold mb-1">Replies</div>
      ${replies.map(
        (item, replyIdx) =>
          html`<${ReplyItemRow}
            key=${replyIdx}
            entryIndex=${entryIndex}
            replyIdx=${replyIdx}
            item=${item}
            allowedFiles=${allowedFiles}
            ctrl=${ctrl}
          />`,
      )}
      <div class="btn-group mb-3">
        <button class="btn btn-sm btn-outline-secondary" onClick=${() => ctrl.addFileReplyItem(entryIndex)}>+ file</button>
        <button class="btn btn-sm btn-outline-secondary" onClick=${() => ctrl.addTextReplyItem(entryIndex)}>+ text</button>
      </div>
    </div>
  `
}

function TriggerRow({ entryIndex, triggerIdx, trigger, ctrl }) {
  const isRegex = trigger.kind === 'regex'
  return html`
    <div class="d-flex gap-1 align-items-center mb-1">
      <select
        class="form-select form-select-sm"
        value=${isRegex ? 'regex' : 'string'}
        onChange=${(e) => ctrl.setTriggerKind(entryIndex, triggerIdx, e.target.value)}
      >
        <option value="string">String</option>
        <option value="regex">Regex</option>
      </select>
      <input
        class="form-control form-control-sm"
        placeholder="trigger"
        value=${trigger.value}
        onInput=${(e) => ctrl.setTriggerValue(entryIndex, triggerIdx, e.target.value)}
      />
      <input
        class="form-control form-control-sm"
        style=${{ width: '6rem', display: isRegex ? '' : 'none' }}
        placeholder="len"
        value=${trigger.regexLength === null ? '' : String(trigger.regexLength)}
        onInput=${(e) => ctrl.setTriggerRegexLength(entryIndex, triggerIdx, parseIntOption(e.target.value))}
      />
      <button class="btn btn-sm btn-outline-danger" onClick=${() => ctrl.removeTrigger(entryIndex, triggerIdx)}>−</button>
    </div>
  `
}

function TriggersEditor({ entryIndex, triggers, ctrl }) {
  return html`
    <div>
      <div class="fw-semibold mb-1">Triggers</div>
      ${triggers.map(
        (trigger, triggerIdx) =>
          html`<${TriggerRow} key=${triggerIdx} entryIndex=${entryIndex} triggerIdx=${triggerIdx} trigger=${trigger} ctrl=${ctrl} />`,
      )}
      <button class="btn btn-sm btn-outline-secondary" onClick=${() => ctrl.addTrigger(entryIndex)}>+ trigger</button>
    </div>
  `
}

function ReplyCard({ entry, allowedFiles, ctrl }) {
  const { index, editable } = entry
  return html`
    <div class="col-12 col-md-4">
      <div class="card shadow-sm">
        <div class="card-body">
          <div class="d-flex align-items-start justify-content-between gap-2">
            <h6 class="card-title mb-2">Reply #${index + 1}</h6>
            <div class="btn-group btn-group-sm">
              <button class="btn btn-outline-danger" title="Delete this reply" onClick=${() => ctrl.deleteEntry(index)}>
                Delete
              </button>
            </div>
          </div>
          ${editable === null
            ? html`<div class="text-muted small">Non-editable entry (kept as-is on save).</div>`
            : html`<div>
                <${RepliesEditor} entryIndex=${index} replies=${editable.replies} allowedFiles=${allowedFiles} ctrl=${ctrl} />
                <${TriggersEditor} entryIndex=${index} triggers=${editable.triggers} ctrl=${ctrl} />
              </div>`}
        </div>
      </div>
    </div>
  `
}

export function App({ ctrl }) {
  const [s, setS] = useState(ctrl.getState())
  useEffect(() => {
    const unsubscribe = ctrl.subscribe(setS)
    ctrl.init()
    return unsubscribe
  }, [ctrl])

  // Ask for confirmation before closing/reloading the tab while there are unsaved changes.
  useEffect(() => {
    if (!s.dirty) return undefined
    const warn = (event) => {
      event.preventDefault()
      event.returnValue = ''
    }
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [s.dirty])

  return html`
    <div>
      <${TopBar} s=${s} ctrl=${ctrl} />
      <${FiltersPanel} s=${s} ctrl=${ctrl} />
      <${StatusBar} status=${s.status} />
      <${PaginationBar} s=${s} ctrl=${ctrl} />
      <div class="row g-3">
        ${s.entries.map((entry) => html`<${ReplyCard} key=${entry.index} entry=${entry} allowedFiles=${s.allowedFiles} ctrl=${ctrl} />`)}
      </div>
    </div>
  `
}
