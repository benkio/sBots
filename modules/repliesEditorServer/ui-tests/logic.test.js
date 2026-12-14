import assert from 'node:assert/strict'
import { test } from 'node:test'
import * as logic from '../src/main/resources/public/logic.js'

const entry = () => ({
  replies: [{ kind: 'text', value: 'a' }],
  triggers: [{ kind: 'string', value: 't', regexLength: null }],
  matcher: 'ContainsOnce',
})

test('totalPages is 0 while the total is unknown and rounds up otherwise', () => {
  assert.equal(logic.totalPages(null, 10), 0)
  assert.equal(logic.totalPages(0, 10), 1)
  assert.equal(logic.totalPages(21, 10), 3)
  assert.equal(logic.totalPages(5, 0), 5)
})

test('pageLabel is empty without a total and formats otherwise', () => {
  assert.equal(logic.pageLabel(1, null, 10), '')
  assert.equal(logic.pageLabel(2, 25, 10), 'Page 2 / 3')
  assert.equal(logic.pageLabel(0, 25, 10), 'Page 1 / 3')
})

test('canPrev / canNext follow the current page', () => {
  assert.equal(logic.canPrev(1), false)
  assert.equal(logic.canPrev(2), true)
  assert.equal(logic.canNext(1, null, 10), false)
  assert.equal(logic.canNext(1, 25, 10), true)
  assert.equal(logic.canNext(3, 25, 10), false)
})

test('pageOffset, insertOffset and pastLastPage', () => {
  assert.equal(logic.pageOffset(3, 10), 20)
  assert.equal(logic.insertOffset(3, 10, 15), 15)
  assert.equal(logic.insertOffset(1, 10, 0), 0)
  assert.equal(logic.pastLastPage(3, 10, 0, 20), true)
  assert.equal(logic.pastLastPage(1, 10, 0, 0), false)
  assert.equal(logic.pastLastPage(2, 10, 3, 13), false)
})

test('parseIntOption accepts integers only', () => {
  assert.equal(logic.parseIntOption('12'), 12)
  assert.equal(logic.parseIntOption(' -3 '), -3)
  assert.equal(logic.parseIntOption(''), null)
  assert.equal(logic.parseIntOption('1.5'), null)
  assert.equal(logic.parseIntOption('x'), null)
})

test('newEntry starts with the first allowed file, or an empty text when there are none', () => {
  assert.deepEqual(logic.newEntry(['f.mp3', 'g.mp3']).replies, [{ kind: 'file', value: 'f.mp3' }])
  assert.deepEqual(logic.newEntry([]).replies, [{ kind: 'text', value: '' }])
})

test('adding a reply item of the other kind replaces the existing items', () => {
  assert.deepEqual(logic.addFileReplyItem(entry(), ['f']).replies, [{ kind: 'file', value: 'f' }])
  const files = { ...entry(), replies: [{ kind: 'file', value: 'f' }] }
  assert.deepEqual(logic.addFileReplyItem(files, ['g']).replies, [{ kind: 'file', value: 'f' }, { kind: 'file', value: 'g' }])
  assert.deepEqual(logic.addTextReplyItem(files).replies, [{ kind: 'text', value: '' }])
  assert.equal(logic.addTextReplyItem(entry()).replies.length, 2)
})

test('reply item edits do not mutate the input', () => {
  const e = entry()
  const edited = logic.setReplyItemValue(e, 0, 'b')
  assert.equal(e.replies[0].value, 'a')
  assert.equal(edited.replies[0].value, 'b')
  assert.deepEqual(logic.removeReplyItem(e, 0).replies, [])
})

test('setTriggerKind to regex defaults the length to the value length, back to string clears it', () => {
  const regex = logic.setTriggerKind(entry(), 0, 'regex')
  assert.deepEqual(regex.triggers[0], { kind: 'regex', value: 't', regexLength: 1 })
  assert.equal(logic.setTriggerKind(logic.setTriggerRegexLength(regex, 0, 7), 0, 'regex').triggers[0].regexLength, 7)
  assert.deepEqual(logic.setTriggerKind(regex, 0, 'string').triggers[0], { kind: 'string', value: 't', regexLength: null })
})

test('trigger edits add, change and remove triggers; out of range indexes are ignored', () => {
  const added = logic.addTrigger(entry())
  assert.equal(added.triggers.length, 2)
  assert.equal(logic.setTriggerValue(added, 1, 'z').triggers[1].value, 'z')
  assert.equal(logic.removeTrigger(added, 0).triggers.length, 1)
  const e = entry()
  assert.equal(logic.setTriggerValue(e, 5, 'z'), e)
  assert.equal(logic.setTriggerKind(e, 5, 'regex'), e)
})
