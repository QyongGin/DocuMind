import assert from 'node:assert/strict'
import test from 'node:test'
import {
  applyInherited,
  buildNotesDraft,
  clearTable,
  countInheritChanges,
  dragLines,
  moveHandle,
  notesFromTables,
  rangesOf,
  tableSelection,
  toggleChecked,
  toggleLine,
} from './noteRanges.js'

// 데이터는 지어낸 학교(가나대학)다. 표 뒤 줄 여섯(n 1~6)
const lineNumbers = [1, 2, 3, 4, 5, 6]

test('줄 누르기: 없으면 넣고 있으면 빼고, 늘 오름차순', () => {
  assert.deepEqual(toggleLine([1, 4], 2), [1, 2, 4])
  assert.deepEqual(toggleLine([1, 2, 4], 2), [1, 4])
  assert.deepEqual(toggleLine([], 6), [6])
})

test('범위 나누기: 이어진 줄끼리 한 덩어리', () => {
  assert.deepEqual(rangesOf([1, 2, 4, 5, 6]), [[1, 2], [4, 6]])
  assert.deepEqual(rangesOf([3]), [[3, 3]])
  assert.deepEqual(rangesOf([]), [])
  assert.deepEqual(rangesOf([5, 1, 2]), [[1, 2], [5, 5]])
})

test('손잡이 끌기: 끝 줄을 아래로 끌면 넘은 줄과 끝 줄이 모두 들어간다', () => {
  assert.deepEqual(moveHandle([2, 3], [2, 3], 'end', 5, lineNumbers), [2, 3, 4, 5])
})

test('손잡이 끌기: 첫 줄을 위로 끌어 넓히기', () => {
  assert.deepEqual(moveHandle([3, 4], [3, 4], 'start', 1, lineNumbers), [1, 2, 3, 4])
})

test('손잡이 끌기: 좁히기는 넘은 줄을 뺀다', () => {
  assert.deepEqual(moveHandle([2, 3, 4, 5], [2, 5], 'end', 3, lineNumbers), [2, 3])
  assert.deepEqual(moveHandle([2, 3, 4, 5], [2, 5], 'start', 4, lineNumbers), [4, 5])
})

test('손잡이 끌기: 반대쪽 끝을 넘지 못하고 한 줄은 남는다', () => {
  assert.deepEqual(moveHandle([2, 3, 4], [2, 4], 'end', 1, lineNumbers), [2])
  assert.deepEqual(moveHandle([2, 3, 4], [2, 4], 'start', 6, lineNumbers), [4])
})

test('손잡이 끌기: 다른 범위까지 넓히면 한 덩어리로 붙는다', () => {
  const merged = moveHandle([1, 2, 5, 6], [1, 2], 'end', 4, lineNumbers)
  assert.deepEqual(merged, [1, 2, 3, 4, 5, 6])
  assert.deepEqual(rangesOf(merged), [[1, 6]])
})

test('손잡이 끌기: 다른 범위는 건드리지 않고, 줄 밖으로는 못 나간다', () => {
  assert.deepEqual(moveHandle([1, 2, 5], [5, 5], 'end', 99, lineNumbers), [1, 2, 5, 6])
  assert.deepEqual(moveHandle([1, 4, 5], [4, 5], 'start', -3, lineNumbers), [1, 2, 3, 4, 5])
})

test('손잡이 끌기: 줄 번호가 이어지지 않아도 있는 번호만 넣는다', () => {
  assert.deepEqual(moveHandle([2], [2, 2], 'end', 7, [1, 2, 5, 7]), [2, 5, 7])
})

test('주석 없음: 그 표의 앞뒤 선택을 모두 푼다', () => {
  assert.deepEqual(clearTable({ after: [1, 2], before: [1] }), { after: [], before: [] })
})

test('표 선택: 초안에 있으면 초안, 없으면 지금 대장에 든 줄', () => {
  const table = {
    tableNumber: 1,
    linesBefore: [{ n: 1, current: true }, { n: 2, current: false }],
    linesAfter: [{ n: 1, current: false }, { n: 2, current: true }, { n: 3, current: true }],
  }
  assert.deepEqual(tableSelection({ tables: { 1: { after: [1], before: [] } } }, table), { after: [1], before: [] })
  assert.deepEqual(tableSelection(null, table), { after: [2, 3], before: [1] })
  assert.deepEqual(notesFromTables([table]), {
    afterReviewed: true, beforeReviewed: true, tables: { 1: { after: [2, 3], before: [1] } }, checkedTables: [],
  })
})

test('물려받기: 받은 표만 덮어쓰고, 바뀌는 표 수를 센다', () => {
  const notes = {
    afterReviewed: true, beforeReviewed: true, checkedTables: [2],
    tables: { 1: { after: [1, 2], before: [] }, 2: { after: [3], before: [1] }, 4: { after: [1], before: [] } },
  }
  const inherit = {
    fromDocumentId: 512,
    tables: [
      { tableNumber: 1, fromTableNumber: 1, after: [1], before: [] },
      { tableNumber: 2, fromTableNumber: 3, after: [3], before: [1] },
      { tableNumber: 3, fromTableNumber: 2, after: [2], before: [] },
    ],
    unmatchedTables: [5],
  }
  assert.equal(countInheritChanges(notes, inherit), 2)
  const next = applyInherited(notes, inherit)
  assert.deepEqual(next.tables, {
    1: { after: [1], before: [] },
    2: { after: [3], before: [1] },
    3: { after: [2], before: [] },
    4: { after: [1], before: [] },
  })
  assert.deepEqual(next.checkedTables, [2])
  assert.deepEqual(notes.tables['1'].after, [1, 2])
})

test('확인함 토글은 표 번호를 넣고 뺀다', () => {
  assert.deepEqual(toggleChecked({ checkedTables: [1] }, 3).checkedTables, [1, 3])
  assert.deepEqual(toggleChecked({ checkedTables: [1, 3] }, 1).checkedTables, [3])
  assert.deepEqual(toggleChecked({}, 2).checkedTables, [2])
})

test('초안 JSON: 표 번호 순, 줄 번호는 중복 없이 오름차순, 없는 줄 번호와 없는 표는 뺀다', () => {
  const tables = [
    { tableNumber: 1, linesBefore: [{ n: 1 }], linesAfter: [{ n: 1 }, { n: 2 }, { n: 3 }] },
    { tableNumber: 2, linesBefore: [], linesAfter: [{ n: 1 }] },
  ]
  const notes = {
    afterReviewed: true, beforeReviewed: true, checkedTables: [2, 2, 9],
    tables: { 2: { after: [1], before: [] }, 1: { after: [3, 1, 3, 8], before: [1] }, 9: { after: [1], before: [] } },
  }
  const draft = buildNotesDraft(notes, tables)
  assert.deepEqual(draft, {
    afterReviewed: true, beforeReviewed: true,
    tables: { 1: { after: [1, 3], before: [1] }, 2: { after: [1], before: [] } },
    checkedTables: [2],
  })
  assert.deepEqual(Object.keys(draft.tables), ['1', '2'])
  assert.equal(JSON.stringify(buildNotesDraft(notes, tables)), JSON.stringify(draft))
})

test('꺼진 줄에서 끌면 지나간 줄이 모두 들어가고, 되돌아오면 줄어든다', () => {
  const lineNumbers = [1, 2, 3, 4, 5, 6]
  assert.deepEqual(dragLines([6], 2, 2, lineNumbers), [2, 6])
  assert.deepEqual(dragLines([6], 2, 4, lineNumbers), [2, 3, 4, 6])
  assert.deepEqual(dragLines([6], 2, 3, lineNumbers), [2, 3, 6])
  // 위로 끌어도 같다
  assert.deepEqual(dragLines([6], 4, 1, lineNumbers), [1, 2, 3, 4, 6])
})

test('켜진 줄에서 끌면 지나간 줄이 모두 빠지고, 지나가지 않은 줄은 남는다', () => {
  const lineNumbers = [1, 2, 3, 4, 5, 6]
  assert.deepEqual(dragLines([1, 2, 3, 4, 6], 2, 2, lineNumbers), [1, 3, 4, 6])
  assert.deepEqual(dragLines([1, 2, 3, 4, 6], 2, 4, lineNumbers), [1, 6])
})

test('끌기는 그 영역에 있는 줄 번호만 넣는다', () => {
  assert.deepEqual(dragLines([], 3, 9, [3, 5, 9]), [3, 5, 9])
})
