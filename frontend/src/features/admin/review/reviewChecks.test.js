import assert from 'node:assert/strict'
import test from 'node:test'
import { buildCheckRequest, CHECK_ITEMS, checkRowLinks, checkRowText, defaultCheckScope } from './reviewChecks.js'

const allItems = CHECK_ITEMS.map((item) => item.id)

test('검사 항목은 명세 8절의 여덟', () => {
  assert.deepEqual(allItems, [
    'SAME_YEAR_MULTI', 'YEAR_MISSING', 'TAB_TABLES', 'NOTES_MISSING',
    'NOTES_CHANGED', 'WEAK_MEMBERS', 'INDEX_MISMATCH', 'DUPLICATE_CONTENT',
  ])
})

test('검사 요청: 여덟 모두 고르면 items를 비우고, 범위에 맞는 칸만 채운다', () => {
  assert.deepEqual(buildCheckRequest({ scope: 'GROUP', documentId: '912', groupKey: '가나대학 학사일정', items: allItems }), {
    scope: 'GROUP', groupKey: '가나대학 학사일정', documentId: null, items: [],
  })
  assert.deepEqual(buildCheckRequest({ scope: 'DOCUMENT', documentId: '912', groupKey: '가나대학 학사일정', items: ['TAB_TABLES'] }), {
    scope: 'DOCUMENT', groupKey: null, documentId: 912, items: ['TAB_TABLES'],
  })
  assert.deepEqual(buildCheckRequest({ scope: 'ALL', documentId: '912', groupKey: 'x', items: ['YEAR_MISSING', 'SAME_YEAR_MULTI'] }), {
    scope: 'ALL', groupKey: null, documentId: null, items: ['SAME_YEAR_MULTI', 'YEAR_MISSING'],
  })
})

test('기본 범위: 묶음이 있으면 이 묶음, 없으면 이 문서', () => {
  assert.equal(defaultCheckScope('가나대학 학사일정'), 'GROUP')
  assert.equal(defaultCheckScope('  '), 'DOCUMENT')
  assert.equal(defaultCheckScope(null), 'DOCUMENT')
})

test('결과 줄 글자', () => {
  assert.equal(
    checkRowText('SAME_YEAR_MULTI', { groupKey: '가나대학 학사일정', academicYear: 2026, documentIds: [620, 621], tablesLosingTab: 2 }),
    '가나대학 학사일정 2026학년도 문서 2개, 탭이 빠지는 표 2개',
  )
  assert.equal(
    checkRowText('INDEX_MISMATCH', { documentId: 621, field: 'GROUP_KEY', db: '가나대학 학사일정', index: ['가나대학 학사 일정'] }),
    '문서 621 묶음: DB 가나대학 학사일정, 색인 가나대학 학사 일정',
  )
  assert.equal(checkRowText('INDEX_MISMATCH', { documentId: 621, field: 'GROUP_KEY', db: null, index: [] }), '문서 621 묶음: DB 없음, 색인 없음')
  assert.equal(checkRowText('TAB_TABLES', { documentId: 620, tableNumber: 2, title: '수강 신청', reason: 'NO_MATCH' }), '문서 620 표 2 수강 신청: 다른 해에 짝 표가 없어요')
  assert.equal(checkRowText('NOTES_MISSING', { documentId: 590, missing: 2 }), '문서 590: 못 찾은 줄 2개')
  assert.equal(checkRowText('DUPLICATE_CONTENT', { contentSha256: 'a1b2c3d4e5f6', documentIds: [1, 2] }), '내용 a1b2c3d4e5f6: 문서 1, 2')
})

test('결과 줄 링크: 문서, 묶음, 색인 맞추기', () => {
  assert.deepEqual(checkRowLinks({ groupKey: '가나대학 학사일정', documentIds: [620, 621] }), {
    documentIds: [620, 621], groupKey: '가나대학 학사일정', syncDocumentId: null,
  })
  assert.deepEqual(checkRowLinks({ documentId: 621, fix: 'INDEX_SYNC' }), {
    documentIds: [621], groupKey: null, syncDocumentId: 621,
  })
  assert.deepEqual(checkRowLinks({ documentId: 510, closestDocumentId: 511, groupKey: 'g' }), {
    documentIds: [510, 511], groupKey: 'g', syncDocumentId: null,
  })
})
