import assert from 'node:assert/strict'
import test from 'node:test'
import {
  buildMergeChange,
  buildMoveChange,
  buildPrimaryChange,
  buildRenameChange,
  buildSplitChange,
  buildYearChange,
  groupChangeProblem,
} from './groupChanges.js'

// 데이터는 지어낸 학교(가나대학)다

test('옮기기: 문서와 옮길 묶음 이름(앞뒤 공백 뺌)', () => {
  assert.deepEqual(buildMoveChange({ documentIds: [621, '621', 590], toGroupKey: '  가나대학 학사일정 공지 ' }), {
    type: 'MOVE',
    documentIds: [621, 590],
    toGroupKey: '가나대학 학사일정 공지',
  })
})

test('옮기기: 빈 이름이면 묶음에서 빼기(toGroupKey: null)', () => {
  const change = buildMoveChange({ documentIds: [621], toGroupKey: '   ' })
  assert.equal(change.toGroupKey, null)
  assert.ok('toGroupKey' in change, 'null도 열쇠로 보낸다')
  assert.equal(JSON.stringify(change), '{"type":"MOVE","documentIds":[621],"toGroupKey":null}')
  assert.equal(groupChangeProblem(change), null)
})

test('합치기: 여러 묶음을 하나로, 받는 묶음도 from에 남긴다', () => {
  assert.deepEqual(
    buildMergeChange({ fromGroupKeys: ['가나대학 학사 일정', '가나대학 학사일정', '가나대학 학사 일정'], toGroupKey: '가나대학 학사일정' }),
    { type: 'MERGE', fromGroupKeys: ['가나대학 학사 일정', '가나대학 학사일정'], toGroupKey: '가나대학 학사일정' },
  )
})

test('이름 고치기: from 하나에 새 이름인 합치기', () => {
  const change = buildRenameChange({ groupKey: '가나대학 학사 일정', newGroupKey: '가나대학 학사일정 ' })
  assert.deepEqual(change, { type: 'MERGE', fromGroupKeys: ['가나대학 학사 일정'], toGroupKey: '가나대학 학사일정' })
  assert.equal(groupChangeProblem(change), null)
  assert.equal(
    groupChangeProblem(buildRenameChange({ groupKey: '가나대학 학사일정', newGroupKey: '가나대학 학사일정' })),
    '지금 이름과 같아요.',
  )
})

test('나누기: 고른 문서를 새 묶음으로, 이미 있는 이름이면 막는다', () => {
  const change = buildSplitChange({ groupKey: '가나대학 학사일정', documentIds: [621], newGroupKey: '가나대학 학사일정 공지' })
  assert.deepEqual(change, {
    type: 'SPLIT', groupKey: '가나대학 학사일정', documentIds: [621], newGroupKey: '가나대학 학사일정 공지',
  })
  assert.equal(groupChangeProblem(change, { existingGroupKeys: ['가나대학 장학금 안내'] }), null)
  assert.equal(
    groupChangeProblem(change, { existingGroupKeys: ['가나대학 학사일정 공지'] }),
    '이미 있는 묶음 이름이에요.',
  )
  assert.equal(groupChangeProblem({ ...change, newGroupKey: null }), '새 묶음 이름을 넣어 주세요.')
})

test('대표 문서: 고르기와 풀기(documentId: null)', () => {
  assert.deepEqual(buildPrimaryChange({ groupKey: '가나대학 학사일정', academicYear: '2026', documentId: 620 }), {
    type: 'PRIMARY', groupKey: '가나대학 학사일정', academicYear: 2026, documentId: 620,
  })
  const release = buildPrimaryChange({ groupKey: '가나대학 학사일정', academicYear: 2026, documentId: null })
  assert.equal(release.documentId, null)
  assert.equal(groupChangeProblem(release), null)
})

test('학년도 고치기: 네 자리 정수, 빈 칸이면 비움(null)', () => {
  assert.deepEqual(buildYearChange({ documentId: '621', academicYear: ' 2025 ' }), {
    type: 'YEAR', documentId: 621, academicYear: 2025,
  })
  const cleared = buildYearChange({ documentId: 621, academicYear: '' })
  assert.equal(cleared.academicYear, null)
  assert.equal(groupChangeProblem(cleared), null)
  assert.equal(groupChangeProblem(buildYearChange({ documentId: 621, academicYear: '25' })), '학년도는 1990~2100 사이로 넣어 주세요.')
  assert.equal(groupChangeProblem(buildYearChange({ documentId: 621, academicYear: '2025.5' })), '학년도는 1990~2100 사이로 넣어 주세요.')
})

test('공통 검사: 문서 없음, 200자 넘는 이름', () => {
  assert.equal(groupChangeProblem(buildMoveChange({ documentIds: [], toGroupKey: '가나대학 학사일정' })), '문서를 골라 주세요.')
  assert.equal(
    groupChangeProblem(buildMoveChange({ documentIds: [621], toGroupKey: '가'.repeat(201) })),
    '묶음 이름은 200자까지예요.',
  )
  assert.equal(groupChangeProblem(buildMergeChange({ fromGroupKeys: [], toGroupKey: '가나대학 학사일정' })), '합칠 묶음을 골라 주세요.')
})
