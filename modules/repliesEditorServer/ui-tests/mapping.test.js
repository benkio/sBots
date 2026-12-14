import assert from 'node:assert/strict'
import { test } from 'node:test'
import { buildJsonFromEditable, extractEditableEntry, mediaFileWrapper } from '../src/main/resources/public/mapping.js'

const media = (wrapper, filepath) => ({
  trigger: { TextTrigger: { triggers: [{ StringTextTriggerValue: 'hello' }] } },
  reply: { MediaReply: { mediaFiles: [{ [wrapper]: { filepath, replyToMessage: false } }], replyToMessage: false } },
  matcher: 'ContainsOnce',
})

test('extractEditableEntry parses MediaReply into file reply items', () => {
  const e = extractEditableEntry(media('Mp3File', 'bot_x.mp3'))
  assert.equal(e.matcher, 'ContainsOnce')
  assert.deepEqual(e.triggers.map((t) => t.value), ['hello'])
  assert.deepEqual(e.replies, [{ kind: 'file', value: 'bot_x.mp3' }])
})

test('extractEditableEntry parses every persisted file kind, including Sticker and MarkdownFile', () => {
  for (const kind of ['Mp3File', 'GifFile', 'VideoFile', 'PhotoFile', 'MarkdownFile', 'Document', 'Sticker']) {
    assert.deepEqual(extractEditableEntry(media(kind, 'f'))?.replies, [{ kind: 'file', value: 'f' }], kind)
  }
})

test('extractEditableEntry parses TextReply as an array or a single string', () => {
  const base = { trigger: { TextTrigger: { triggers: [{ StringTextTriggerValue: 'ciao' }] } }, matcher: 'StartWith' }
  const many = extractEditableEntry({ ...base, reply: { TextReply: { text: ['one', 'two'], replyToMessage: false } } })
  assert.deepEqual(many.replies, [{ kind: 'text', value: 'one' }, { kind: 'text', value: 'two' }])
  assert.equal(many.matcher, 'StartWith')
  const one = extractEditableEntry({ ...base, reply: { TextReply: { text: 'solo' } } })
  assert.deepEqual(one.replies, [{ kind: 'text', value: 'solo' }])
})

test('extractEditableEntry parses string and regex triggers and defaults the matcher', () => {
  const e = extractEditableEntry({
    trigger: {
      TextTrigger: {
        triggers: [
          { StringTextTriggerValue: 'a' },
          { RegexTextTriggerValue: { trigger: 'b.*', regexLength: 3 } },
          { Unknown: 1 },
        ],
      },
    },
    reply: { TextReply: { text: ['x'] } },
  })
  assert.equal(e.matcher, 'ContainsOnce')
  assert.deepEqual(e.triggers, [
    { kind: 'string', value: 'a', regexLength: null },
    { kind: 'regex', value: 'b.*', regexLength: 3 },
  ])
})

test('extractEditableEntry returns null for shapes the editor cannot represent', () => {
  assert.equal(extractEditableEntry({}), null)
  assert.equal(extractEditableEntry({ trigger: { Other: {} }, reply: { TextReply: { text: [] } } }), null)
  const triggers = { TextTrigger: { triggers: [] } }
  assert.equal(extractEditableEntry({ trigger: triggers, reply: { Other: {} } }), null)
  assert.equal(extractEditableEntry({ trigger: triggers, reply: { TextReply: { text: [1] } } }), null)
})

test('buildJsonFromEditable produces MediaReply when replies are all files', () => {
  const { value } = buildJsonFromEditable({
    replies: [{ kind: 'file', value: 'a.mp3' }, { kind: 'file', value: 'b.jpg' }],
    triggers: [{ kind: 'string', value: 'hi', regexLength: null }],
    matcher: 'ContainsOnce',
  })
  assert.deepEqual(value.reply.MediaReply.mediaFiles, [
    { Mp3File: { filepath: 'a.mp3', replyToMessage: false } },
    { PhotoFile: { filepath: 'b.jpg', replyToMessage: false } },
  ])
  assert.deepEqual(value.trigger, { TextTrigger: { triggers: [{ StringTextTriggerValue: 'hi' }] } })
})

test('buildJsonFromEditable produces TextReply when replies are all texts, and an empty one when there are none', () => {
  const entry = { replies: [{ kind: 'text', value: 'x' }], triggers: [], matcher: 'm' }
  assert.deepEqual(buildJsonFromEditable(entry).value.reply, { TextReply: { text: ['x'], replyToMessage: false } })
  assert.deepEqual(buildJsonFromEditable({ ...entry, replies: [] }).value.reply, {
    TextReply: { text: [], replyToMessage: false },
  })
})

test('buildJsonFromEditable builds regex triggers', () => {
  const { value } = buildJsonFromEditable({
    replies: [],
    triggers: [{ kind: 'regex', value: 'r', regexLength: 1 }],
    matcher: 'm',
  })
  assert.deepEqual(value.trigger.TextTrigger.triggers, [{ RegexTextTriggerValue: { trigger: 'r', regexLength: 1 } }])
})

test('buildJsonFromEditable rejects mixing file and text replies', () => {
  const { error } = buildJsonFromEditable({
    replies: [{ kind: 'file', value: 'a.mp3' }, { kind: 'text', value: 'x' }],
    triggers: [],
    matcher: 'm',
  })
  assert.match(error, /cannot mix/)
})

test('buildJsonFromEditable rejects regex triggers without regexLength', () => {
  const { error } = buildJsonFromEditable({
    replies: [],
    triggers: [{ kind: 'regex', value: 'r', regexLength: null }],
    matcher: 'm',
  })
  assert.match(error, /missing regexLength/)
})

test('mediaFileWrapper picks the wrapper from the file extension', () => {
  const cases = {
    'a.mp3': 'Mp3File', 'a.jpg': 'PhotoFile', 'a.png': 'PhotoFile', 'funnyGif.mp4': 'GifFile',
    'a.mp4': 'VideoFile', 'a.md': 'MarkdownFile', 'a.sticker': 'Sticker', 'a.pdf': 'Document',
  }
  for (const [file, wrapper] of Object.entries(cases)) assert.equal(mediaFileWrapper(file), wrapper, file)
})

test('an editable entry survives a build/extract round trip', () => {
  const entry = {
    replies: [{ kind: 'file', value: 'a.mp3' }],
    triggers: [{ kind: 'string', value: 's', regexLength: null }, { kind: 'regex', value: 'r', regexLength: 2 }],
    matcher: 'ContainsOnce',
  }
  assert.deepEqual(extractEditableEntry(buildJsonFromEditable(entry).value), entry)
})
