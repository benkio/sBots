// Pure conversion between the raw reply JSON of the server and the editable form model.
//
// EditableEntry = { replies: [{kind: 'file'|'text', value}], triggers: [{kind: 'string'|'regex', value, regexLength}], matcher }
// Builders return { value } on success and { error } on failure.

// "Sticker" is the persisted data key of TelegramSticker, kept for backward compatibility.
const FILE_KINDS = ['Mp3File', 'GifFile', 'VideoFile', 'PhotoFile', 'MarkdownFile', 'Document', 'Sticker']

const isString = (x) => typeof x === 'string'
const isObject = (x) => x !== null && typeof x === 'object' && !Array.isArray(x)

function extractTriggers(json) {
  const triggers = json?.trigger?.TextTrigger?.triggers
  if (!Array.isArray(triggers)) return null
  return triggers.flatMap((tj) => {
    if (isString(tj?.StringTextTriggerValue)) {
      return [{ kind: 'string', value: tj.StringTextTriggerValue, regexLength: null }]
    }
    const regex = tj?.RegexTextTriggerValue
    if (isString(regex?.trigger)) {
      const len = Number.isInteger(regex.regexLength) ? regex.regexLength : null
      return [{ kind: 'regex', value: regex.trigger, regexLength: len }]
    }
    return []
  })
}

function extractReplies(json) {
  const reply = json?.reply
  if (!isObject(reply)) return null
  const mediaFiles = reply.MediaReply?.mediaFiles
  if (Array.isArray(mediaFiles)) {
    return mediaFiles.flatMap((mf) => {
      const kind = FILE_KINDS.find((k) => isString(mf?.[k]?.filepath))
      return kind ? [{ kind: 'file', value: mf[kind].filepath }] : []
    })
  }
  const text = reply.TextReply?.text
  if (Array.isArray(text) && text.every(isString)) {
    return text.map((value) => ({ kind: 'text', value }))
  }
  if (isString(text)) return [{ kind: 'text', value: text }]
  return null
}

// Returns an EditableEntry, or null when the entry has a shape the editor cannot represent
// (it is then kept as-is on the server).
export function extractEditableEntry(json) {
  const matcher = isString(json?.matcher) ? json.matcher : 'ContainsOnce'
  const triggers = extractTriggers(json)
  const replies = extractReplies(json)
  if (triggers === null || replies === null) return null
  return { replies, triggers, matcher }
}

export function mediaFileWrapper(filename) {
  if (filename.endsWith('.mp3')) return 'Mp3File'
  if (filename.endsWith('.jpg') || filename.endsWith('.png')) return 'PhotoFile'
  if (filename.endsWith('Gif.mp4')) return 'GifFile'
  if (filename.endsWith('.mp4')) return 'VideoFile'
  if (filename.endsWith('.md')) return 'MarkdownFile'
  if (filename.endsWith('.sticker')) return 'Sticker'
  return 'Document'
}

function buildTrigger(t) {
  if (t.kind === 'string') return { value: { StringTextTriggerValue: t.value } }
  if (t.regexLength === null || t.regexLength === undefined) {
    return { error: `Regex trigger '${t.value}' is missing regexLength` }
  }
  return { value: { RegexTextTriggerValue: { trigger: t.value, regexLength: t.regexLength } } }
}

function buildReply(replies) {
  const kinds = [...new Set(replies.map((r) => r.kind))]
  if (kinds.length === 0) return { value: { TextReply: { text: [], replyToMessage: false } } }
  if (kinds.length > 1) return { error: 'Replies cannot mix file and text items in the same entry' }
  if (kinds[0] === 'file') {
    const mediaFiles = replies.map((r) => ({
      [mediaFileWrapper(r.value)]: { filepath: r.value, replyToMessage: false },
    }))
    return { value: { MediaReply: { mediaFiles, replyToMessage: false } } }
  }
  return { value: { TextReply: { text: replies.map((r) => r.value), replyToMessage: false } } }
}

export function buildJsonFromEditable(entry) {
  const triggers = []
  for (const t of entry.triggers) {
    const built = buildTrigger(t)
    if (built.error !== undefined) return built
    triggers.push(built.value)
  }
  const reply = buildReply(entry.replies)
  if (reply.error !== undefined) return reply
  return {
    value: {
      trigger: { TextTrigger: { triggers } },
      reply: reply.value,
      matcher: entry.matcher,
    },
  }
}
