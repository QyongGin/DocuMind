import assert from 'node:assert/strict'
import test from 'node:test'
import { editionKey, shownReferences } from './tableEditions.js'

// 데이터는 지어낸 학교(가나대학)다
const doc = (title) => ({ title, url: `https://www.ganada.ac.kr/${title}`, attachmentNames: [] })
const table = (title) => ({ reference: title ? doc(title) : null })
const titles = (references) => references.map((reference) => reference.title)

test('판을 바꾸지 않으면 참고한 문서가 그대로다', () => {
  const references = [doc('2026 현황'), doc('휴학 안내')]
  assert.deepEqual(shownReferences(references, [table('2026 현황')], [table('2026 현황')]), references)
  assert.deepEqual(shownReferences(references, [], []), references)
})

test('고른 판의 문서로 그 자리에서 바꾸고 나머지는 둔다', () => {
  const references = [doc('휴학 안내'), doc('2026 현황'), doc('등록금')]
  assert.deepEqual(titles(shownReferences(references, [table('2026 현황')], [table('2025 현황')])), [
    '휴학 안내',
    '2025 현황',
    '등록금',
  ])
})

test('같은 문서의 다른 표를 그대로 보이면 두 문서를 모두 둔다', () => {
  const references = [doc('2026 현황')]
  const tables = [table('2026 현황'), table('2026 현황')]
  assert.deepEqual(titles(shownReferences(references, tables, [table('2025 현황'), table('2026 현황')])), ['2025 현황', '2026 현황'])
})

test('바꾼 문서가 이미 있으면 한 번만 두고, 참고한 문서가 없는 표는 건드리지 않는다', () => {
  const references = [doc('2026 현황'), doc('2025 현황')]
  assert.deepEqual(titles(shownReferences(references, [table('2026 현황')], [table('2025 현황')])), ['2025 현황'])
  assert.deepEqual(titles(shownReferences(references, [table(null)], [table(null)])), ['2026 현황', '2025 현황'])
})

test('문서 번호와 표 번호가 모두 같아야 같은 판이다', () => {
  assert.equal(editionKey({ documentId: 61, tableNumber: 1 }), editionKey({ documentId: 61, tableNumber: 1, academicYear: 2026 }))
  assert.notEqual(editionKey({ documentId: 61, tableNumber: 1 }), editionKey({ documentId: 6, tableNumber: 11 }))
  assert.notEqual(editionKey({ documentId: 61, tableNumber: 1 }), editionKey({ documentId: 61, tableNumber: 2 }))
})
