import assert from 'node:assert/strict'
import test from 'node:test'
import { guideStorageKey, hasSeenGuide, markGuideSeen } from './guideStorage.js'

function memoryStorage() {
  const values = new Map()
  return {
    getItem: (key) => (values.has(key) ? values.get(key) : null),
    setItem: (key, value) => values.set(key, String(value)),
    values,
  }
}

test('열쇠 이름은 documind.admin.guide.<화면>.v1', () => {
  assert.equal(guideStorageKey('documents'), 'documind.admin.guide.documents.v1')
  assert.equal(guideStorageKey('groups'), 'documind.admin.guide.groups.v1')
})

test('처음에는 안 봤고, 닫으면 seen으로 기억한다', () => {
  const storage = memoryStorage()
  assert.equal(hasSeenGuide('documents', storage), false)
  markGuideSeen('documents', storage)
  assert.equal(storage.values.get('documind.admin.guide.documents.v1'), 'seen')
  assert.equal(hasSeenGuide('documents', storage), true)
  assert.equal(hasSeenGuide('groups', storage), false)
})

test('seen이 아닌 값은 안 본 것으로 친다', () => {
  const storage = memoryStorage()
  storage.setItem('documind.admin.guide.documents.v1', 'yes')
  assert.equal(hasSeenGuide('documents', storage), false)
})

test('저장소를 못 쓰면 본 것으로 쳐서 매번 뜨지 않게 한다', () => {
  const broken = {
    getItem: () => { throw new Error('막힘') },
    setItem: () => { throw new Error('막힘') },
  }
  assert.equal(hasSeenGuide('documents', broken), true)
  assert.doesNotThrow(() => markGuideSeen('documents', broken))
  assert.equal(hasSeenGuide('documents', null), true)
})
