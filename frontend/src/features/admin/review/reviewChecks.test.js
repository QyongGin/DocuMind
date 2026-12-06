import assert from 'node:assert/strict'
import test from 'node:test'
import { buildCheckRequest, CHECK_ITEMS, checkRowLinks, checkRowText, checkSummaryText, checkTargetText, defaultCheckScope, NOTES_IMPORT_TEXT } from './reviewChecks.js'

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
  assert.equal(checkRowText('TAB_TABLES', { documentId: 620, tableNumber: 2, title: '수강 신청', reason: 'NO_MATCH' }), '문서 620 표 2 수강 신청: 짝 표 없음')
  // 검사 TAB_TABLES는 명세 코드(NO_YEAR, NO_OTHER_YEAR_DOC)를 쓴다
  assert.equal(checkRowText('TAB_TABLES', { documentId: 600, tableNumber: 1, title: '주요 일정', reason: 'NO_YEAR' }), '문서 600 표 1 주요 일정: 학년도 빔')
  assert.equal(checkRowText('TAB_TABLES', { documentId: 600, tableNumber: 1, title: '주요 일정', reason: 'REVIEW_PENDING' }), '문서 600 표 1 주요 일정: 검토 대기')
  assert.equal(
    checkRowText('INDEX_MISMATCH', { documentId: 600, field: 'INDEX_MISSING', db: null, index: [], fix: 'INDEX_SYNC' }),
    '문서 600: 색인에 이 문서가 없어요',
  )
  assert.equal(checkRowText('NOTES_MISSING', { documentId: 590, missing: 2 }), '문서 590: 못 찾은 줄 2개')
  assert.equal(checkRowText('DUPLICATE_CONTENT', { contentSha256: 'a1b2c3d4e5f6', documentIds: [1, 2] }), '내용 a1b2c3d4e5f6: 문서 1, 2')
})

test('결과 줄 링크: 문서, 묶음, 색인 맞추기', () => {
  assert.deepEqual(checkRowLinks({ groupKey: '가나대학 학사일정', documentIds: [620, 621] }), {
    documentIds: [620, 621], groupKey: '가나대학 학사일정', syncDocumentId: null, notesImport: false,
  })
  assert.deepEqual(checkRowLinks({ documentId: 621, fix: 'INDEX_SYNC' }), {
    documentIds: [621], groupKey: null, syncDocumentId: 621, notesImport: false,
  })
  assert.deepEqual(checkRowLinks({ documentId: 510, closestDocumentId: 511, groupKey: 'g' }), {
    documentIds: [510, 511], groupKey: 'g', syncDocumentId: null, notesImport: false,
  })
})

test('결과 제목의 대상: 문서 번호, 묶음 이름, 전체', () => {
  assert.equal(checkTargetText({ scope: 'DOCUMENT', target: '912' }), '문서 912')
  assert.equal(checkTargetText({ scope: 'GROUP', target: '가나대학 학사일정' }), '가나대학 학사일정')
  assert.equal(checkTargetText({ scope: 'ALL', target: null }), '전체')
  assert.equal(checkTargetText(null), '')
})

test('반영 뒤 검사 한 줄: 볼 것(WARN) 항목 수, SKIPPED와 OK는 세지 않음', () => {
  const result = { status: 'DONE', items: [
    { item: 'SAME_YEAR_MULTI', level: 'WARN' }, { item: 'TAB_TABLES', level: 'WARN' },
    { item: 'WEAK_MEMBERS', level: 'SKIPPED' }, { item: 'NOTES_MISSING', level: 'OK' },
  ] }
  assert.equal(checkSummaryText(result), '검사에서 볼 것 2가지가 있어요.')
  assert.equal(checkSummaryText({ status: 'DONE', items: [{ level: 'OK' }] }), '검사에서 볼 것이 없어요.')
  assert.equal(checkSummaryText({ status: 'FAILED', items: [] }), '검사하지 못했어요.')
})

test('주석 확인 어긋남의 고침이 NOTES_IMPORT면 색인 맞추기 대신 대장 넣기 안내', () => {
  const row = { documentId: 21, field: 'NOTES_REVIEWED', db: false, index: [true], fix: 'NOTES_IMPORT' }
  assert.deepEqual(checkRowLinks(row), { documentIds: [21], groupKey: null, syncDocumentId: null, notesImport: true })
  assert.equal(checkRowText('INDEX_MISMATCH', row), '문서 21 주석 확인: DB 안 함, 색인 확인함')
  assert.equal(NOTES_IMPORT_TEXT, '주석 대장을 먼저 넣어야 해요. 색인 맞추기는 넣은 뒤에 해요.')
})
