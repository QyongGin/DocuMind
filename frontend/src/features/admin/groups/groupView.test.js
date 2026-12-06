import assert from 'node:assert/strict'
import test from 'node:test'
import {
  changeErrorText,
  countMultiDocGroups,
  errorCode,
  filterGroups,
  groupWarnings,
  mismatchDocumentIds,
  revertBlockReason,
  appliedText,
  changeList,
  tabReasonText,
  warningText,
  summarizePreview,
  yearRows,
} from './groupView.js'

// 데이터는 지어낸 학교(가나대학)다
const groups = [
  { groupKey: '가나대학 장학금 안내', documentCount: 4, years: [2023, 2024, 2025, 2026],
    multiDocYears: [], missingYearCount: 0, pendingCount: 1 },
  { groupKey: '가나대학 학사일정', documentCount: 5, years: [2025, 2026],
    multiDocYears: [{ academicYear: 2026, documentCount: 2, primaryDocumentId: null }],
    missingYearCount: 1, pendingCount: 0 },
  { groupKey: '가나대학 기숙사 안내', documentCount: 2, years: [2025],
    multiDocYears: [], missingYearCount: 1, pendingCount: 0 },
]

test('미리 보기 요약: 해 탭 증감은 생김 빼기 사라짐', () => {
  const summary = summarizePreview({
    gained: [{ documentId: 620, tableNumber: 1 }, { documentId: 620, tableNumber: 2 }, { documentId: 590, tableNumber: 1 }],
    lost: [{ documentId: 621, tableNumber: 1 }],
    warnings: [],
  })
  assert.equal(summary.net, 2)
  assert.equal(summary.netLabel, '해 탭 +2')
  assert.equal(summary.lostLabel, '사라지는 표 1개')
})

test('미리 보기 요약: 줄어들면 빼기 기호, 그대로면 0, 사라짐이 없으면 빨간 글 없음', () => {
  assert.equal(summarizePreview({ gained: [], lost: [{}, {}] }).netLabel, '해 탭 −2')
  const same = summarizePreview({ gained: [], lost: [], warnings: [] })
  assert.equal(same.netLabel, '해 탭 0')
  assert.equal(same.lostLabel, null)
})

test('미리 보기 경고 글: 서버 문구를 그대로, 없으면 코드로 만든다', () => {
  const summary = summarizePreview({
    gained: [], lost: [],
    warnings: [
      { code: 'MULTI_MATCH_IN_YEAR', academicYear: 2026, message: '2026학년도에 문서가 둘이라 표 2개가 탭에서 빠져요. 대표 문서를 고르세요.' },
      { code: 'YEAR_MISSING', groupKey: '가나대학 학사일정' },
      { code: 'GROUP_EMPTIED', groupKey: '가나대학 학사일정 공지' },
      { code: 'MULTI_MATCH_IN_YEAR', academicYear: 2025 },
    ],
  })
  assert.deepEqual(summary.warnings, [
    '2026학년도에 문서가 둘이라 표 2개가 탭에서 빠져요. 대표 문서를 고르세요.',
    '가나대학 학사일정에 학년도가 빈 문서가 있어요.',
    '가나대학 학사일정 공지에 문서가 하나만 남아요.',
    '2025학년도에 문서가 여럿이에요. 대표 문서를 고르세요.',
  ])
})

test('미리 보기 요약: 빈 응답도 0으로 읽는다', () => {
  const summary = summarizePreview(null)
  assert.equal(summary.net, 0)
  assert.deepEqual(summary.warnings, [])
})

test('묶음 목록: 같은 해 여럿 수와 거르기', () => {
  assert.equal(countMultiDocGroups(groups), 1)
  assert.deepEqual(filterGroups(groups, { multiOnly: true }).map((group) => group.groupKey), ['가나대학 학사일정'])
  assert.deepEqual(
    filterGroups(groups, { missingYearOnly: true }).map((group) => group.groupKey),
    ['가나대학 학사일정', '가나대학 기숙사 안내'],
  )
  assert.equal(filterGroups(groups, {}).length, 3)
})

test('대표 문서를 고른 해는 같은 해 여럿으로 세지 않는다', () => {
  const resolved = { groupKey: '가나대학 학사일정', documentCount: 3, years: [2025, 2026],
    multiDocYears: [{ academicYear: 2026, documentCount: 2, primaryDocumentId: 620 }], missingYearCount: 0 }
  assert.equal(countMultiDocGroups([resolved]), 0)
  assert.deepEqual(filterGroups([resolved], { multiOnly: true }), [])
  assert.deepEqual(groupWarnings(resolved), [])
})

test('묶음 행 경고 글', () => {
  assert.deepEqual(groupWarnings(groups[1]), ['2026학년도 문서 2개', '학년도 빈 문서 1개'])
  assert.deepEqual(groupWarnings(groups[0]), [])
})

test('해마다 문서: 학년도 큰 순, 학년도 빈 문서는 맨 아래, 같은 해 여럿 표시', () => {
  const rows = yearRows([
    { documentId: 590, academicYear: 2025, yearPrimary: false },
    { documentId: 700, academicYear: null, yearPrimary: false },
    { documentId: 621, academicYear: 2026, yearPrimary: false },
    { documentId: 620, academicYear: 2026, yearPrimary: true },
  ])
  assert.deepEqual(rows.map((row) => row.academicYear), [2026, 2025, null])
  assert.equal(rows[0].multi, true)
  assert.equal(rows[0].primaryDocumentId, 620)
  assert.deepEqual(rows[0].documents.map((document) => document.documentId), [620, 621])
  assert.equal(rows[1].multi, false)
  assert.equal(rows[2].multi, false, '학년도 빈 문서는 같은 해로 묶지 않는다')
})

test('오류 코드: 응답 code를 읽고, 없으면 data.code', () => {
  assert.equal(errorCode(Object.assign(new Error('x'), { code: 'CHANGE_IN_PROGRESS' })), 'CHANGE_IN_PROGRESS')
  assert.equal(errorCode(Object.assign(new Error('x'), { data: { code: 'CHANGE_NOT_LATEST' } })), 'CHANGE_NOT_LATEST')
  assert.equal(errorCode(new Error('x')), null)
})

test('반영 실패 글: 서버 문구에 막는 반영 번호를 붙인다', () => {
  const busy = Object.assign(new Error('이 문서는 반영 중이에요.'), { status: 409, code: 'CHANGE_IN_PROGRESS' })
  assert.equal(changeErrorText(busy), '이 문서는 반영 중이에요. 끝난 뒤 다시 해 주세요.')
  const notLatest = Object.assign(new Error('더 최근 반영이 있어 되돌릴 수 없어요.'), {
    status: 409, code: 'CHANGE_NOT_LATEST', detail: { blockingChangeId: 305 },
  })
  assert.equal(changeErrorText(notLatest), '더 최근 반영이 있어 되돌릴 수 없어요. 막는 기록 #305')
  assert.equal(changeErrorText(new Error('서버와 통신하지 못했습니다.')), '서버와 통신하지 못했습니다.')
})

test('되돌리기 막힘 까닭: 서버의 revertBlockedReason 코드', () => {
  assert.equal(revertBlockReason({ revertible: true, revertBlockedReason: null }), null)
  const cases = {
    KIND_NOT_REVERTIBLE: '되돌리지 않는 종류예요.',
    APPLYING: '반영하고 있어요.',
    ALREADY_REVERTED: '이미 되돌렸어요.',
    FAILED: '실패해서 바뀐 것이 없어요.',
    MISMATCH: '색인을 먼저 맞춰 주세요.',
    NOT_LATEST: '더 최근 반영이 있어요.',
  }
  Object.entries(cases).forEach(([code, text]) => {
    // kind, status로 짐작하지 않고 코드만 본다
    assert.equal(revertBlockReason({ kind: 'MOVE', status: 'APPLIED', revertible: false, revertBlockedReason: code }), text)
  })
  assert.equal(revertBlockReason({ kind: 'MOVE', status: 'APPLIED', revertible: false }), '되돌릴 수 없어요.')
})

test('최근 반영 목록은 { changes, total, page, size }에서 읽는다', () => {
  const entry = { id: 8, kind: 'MOVE', status: 'APPLIED', revertible: true, revertBlockedReason: null }
  assert.deepEqual(changeList({ changes: [entry], total: 1, page: 0, size: 5 }), [entry])
  assert.deepEqual(changeList(null), [])
})

test('미리 보기 경고: YEAR_MISSING은 문서 이름으로', () => {
  const warning = { code: 'YEAR_MISSING', groupKey: '가나대학 학사일정', documentId: 600 }
  assert.equal(warningText(warning, { 600: '가나대학 학사일정 별첨' }), '가나대학 학사일정 별첨에 학년도가 없어요.')
  assert.equal(warningText(warning), '문서 600에 학년도가 없어요.')
  assert.equal(warningText({ ...warning, message: '서버 문구' }), '서버 문구')
})

test('탭 안 뜨는 까닭: 판 찾기 이름과 검사 코드가 같은 글', () => {
  assert.equal(tabReasonText('YEAR_MISSING'), tabReasonText('NO_YEAR'))
  assert.equal(tabReasonText('NO_OTHER_YEAR'), tabReasonText('NO_OTHER_YEAR_DOC'))
  ;['NO_GROUP', 'YEAR_MISSING', 'REVIEW_PENDING', 'NO_OTHER_YEAR', 'NO_MATCH', 'MULTI_MATCH_IN_YEAR'].forEach((code) => {
    assert.notEqual(tabReasonText(code), code, code)
  })
})

test('색인 어긋남 문서', () => {
  assert.deepEqual(
    mismatchDocumentIds({ documents: [
      { documentId: 620, lastChangeStatus: 'APPLIED' },
      { documentId: 621, lastChangeStatus: 'MISMATCH' },
    ] }),
    [621],
  )
  assert.deepEqual(mismatchDocumentIds(null), [])
})

test('반영 뒤 한 줄: 기록의 preview(미리 보기 전체)에서 표 수를 센다', () => {
  // backend GET /api/admin/changes/{id}의 preview 칸 모양
  const change = { id: 8, status: 'APPLIED', preview: {
    tablesBefore: 4, tablesAfter: 4, unchanged: 2, groups: [], warnings: [],
    gained: [{ documentId: 17, tableNumber: 1, title: '학사일정', years: [2026, 2025] }],
    lost: [{ documentId: 15, tableNumber: 1, title: '학사일정', years: [2026, 2025], reason: 'MULTI_MATCH_IN_YEAR' }],
  } }
  assert.equal(appliedText(change), '반영했어요. 해 탭 생김 1, 사라짐 1')
  assert.equal(appliedText({ preview: null }), '반영했어요. 해 탭 생김 0, 사라짐 0')
})
