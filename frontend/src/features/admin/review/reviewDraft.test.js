import assert from 'node:assert/strict'
import test from 'node:test'
import {
  buildDraftBody,
  draftFromReview,
  isStaleDraftError,
  saveErrorState,
  memberRows,
  sameYearMembers,
  selectCandidateGroup,
  setAcademicYear,
  setNewGroup,
  setNoGroup,
  toggleMember,
  yearCandidates,
} from './reviewDraft.js'

// 데이터는 지어낸 학교(가나대학)다
const scholarship = {
  groupKey: '가나대학 장학금 안내', documentCount: 3, years: [2024, 2025],
  members: [
    { documentId: 512, title: '2025학년도 장학금 안내', academicYear: 2025, postedAt: '2025-02-12',
      groupKey: '가나대학 장학금 안내', signals: { title: true, header: true, body: true, boardFormat: true } },
    { documentId: 511, title: '2024학년도 장학금 안내', academicYear: 2024, postedAt: '2024-02-10',
      groupKey: '가나대학 장학금 안내', signals: { title: true, header: false, body: true, boardFormat: true } },
    { documentId: 530, title: '2026학년도 교외 장학금', academicYear: 2026, postedAt: '2026-01-30',
      groupKey: null, renamed: true, weak: true, signals: { title: false, header: true, body: false, boardFormat: true } },
  ],
}

const reviewData = {
  document: { id: 912, reviewStatus: 'PENDING', searchExcluded: true },
  current: { groupKey: null, academicYear: 2026, yearPrimary: false, searchExcluded: true, notesLedger: null },
  review: {
    draftVersion: 3,
    candidates: {
      group: [scholarship],
      year: [
        { year: 2026, source: '제목 학년도', evidence: '2026학년도 장학금 안내' },
        { year: 2026, source: '게시일', evidence: '2026-02-10' },
        { year: 2025, source: '본문', evidence: '2025학년도 2학기부터' },
      ],
    },
    draft: {
      groupKey: '가나대학 장학금 안내', memberIds: [511, 512], academicYear: 2026, yearPrimary: false, searchable: true,
      notes: { afterReviewed: true, beforeReviewed: true, tables: { 1: { after: [1, 2], before: [] } } },
    },
  },
}

test('초안: 열린 검토의 초안을 그대로 쓴다', () => {
  const draft = draftFromReview(reviewData)
  assert.equal(draft.groupKey, '가나대학 장학금 안내')
  assert.deepEqual(draft.memberIds, [511, 512])
  assert.equal(draft.searchable, true)
  assert.deepEqual(draft.notes.tables['1'].after, [1, 2])
})

test('초안: 열린 검토가 없으면 지금 DB 값으로 채운다', () => {
  const draft = draftFromReview({
    ...reviewData,
    current: { groupKey: '가나대학 학사일정', academicYear: 2025, yearPrimary: true, searchExcluded: false },
    review: null,
  })
  assert.deepEqual(draft, {
    groupKey: '가나대학 학사일정', memberIds: [], academicYear: 2025, yearPrimary: true, searchable: true, notes: null,
  })
})

test('묶음 고르기: 그 묶음의 지금 구성원만 체크하고 대표 문서를 푼다', () => {
  const draft = selectCandidateGroup({ ...draftFromReview(reviewData), groupKey: null, memberIds: [], yearPrimary: true }, scholarship)
  assert.equal(draft.groupKey, '가나대학 장학금 안내')
  assert.deepEqual(draft.memberIds, [512, 511])
  assert.equal(draft.yearPrimary, false)
})

test('새 묶음과 묶음 없음은 구성원을 비운다', () => {
  const base = draftFromReview(reviewData)
  assert.deepEqual(setNewGroup(base, '가나대학 교외 장학').memberIds, [])
  assert.equal(setNewGroup(base, '가나대학 교외 장학').groupKey, '가나대학 교외 장학')
  const none = setNoGroup({ ...base, yearPrimary: true })
  assert.equal(none.groupKey, null)
  assert.deepEqual(none.memberIds, [])
  assert.equal(none.yearPrimary, false)
})

test('구성원 넣고 빼기', () => {
  const base = draftFromReview(reviewData)
  assert.deepEqual(toggleMember(base, 530).memberIds, [511, 512, 530])
  assert.deepEqual(toggleMember(base, 511).memberIds, [512])
})

test('학년도: 빈 글자는 null, 숫자가 아니면 그대로 두고, 바뀌면 대표 문서를 푼다', () => {
  const base = { ...draftFromReview(reviewData), yearPrimary: true }
  assert.equal(setAcademicYear(base, '').academicYear, null)
  assert.equal(setAcademicYear(base, '2025').academicYear, 2025)
  assert.equal(setAcademicYear(base, '2025').yearPrimary, false)
  assert.equal(setAcademicYear(base, '2026').yearPrimary, true)
  assert.equal(setAcademicYear(base, '20a6'), base)
})

test('학년도 후보: 같은 해는 한 칩으로 모으고 근거 종류를 모두 적는다', () => {
  assert.deepEqual(yearCandidates(reviewData.review.candidates), [
    { year: 2026, sources: ['제목 학년도', '게시일'], evidence: '2026학년도 장학금 안내' },
    { year: 2025, sources: ['본문'], evidence: '2025학년도 2학기부터' },
  ])
  assert.deepEqual(yearCandidates(null), [])
})

test('구성원 행: 고른 묶음의 후보와 찾아 넣은 문서를 함께, 체크는 초안 기준', () => {
  const draft = toggleMember(draftFromReview(reviewData), 700)
  const rows = memberRows(reviewData.review.candidates.group, draft, {
    700: { documentId: 700, title: '가나대학_장학_공지.pdf', academicYear: 2026 },
  })
  assert.deepEqual(rows.map((row) => [row.documentId, row.checked]), [[512, true], [511, true], [530, false], [700, true]])
  assert.equal(rows[3].signals, null)
})

test('구성원 행: 후보에 없고 정보도 없는 문서는 번호로 보인다', () => {
  const rows = memberRows([], { ...draftFromReview(reviewData), memberIds: [510] }, {})
  assert.deepEqual(rows, [{ documentId: 510, title: '문서 510', academicYear: null, postedAt: null, signals: null, checked: true }])
})

test('같은 해 문서: 체크한 구성원 가운데 학년도가 같은 것', () => {
  const draft = toggleMember(draftFromReview(reviewData), 530)
  const rows = memberRows(reviewData.review.candidates.group, draft, {})
  assert.deepEqual(sameYearMembers(draft, rows).map((row) => row.documentId), [530])
  assert.deepEqual(sameYearMembers({ ...draft, academicYear: null }, rows), [])
  assert.deepEqual(sameYearMembers({ ...draft, groupKey: null }, rows), [])
})

test('초안 본문: 이름은 앞뒤 공백을 빼고 빈 이름은 묶음 없음, 자기 문서는 구성원에서 뺌', () => {
  const body = buildDraftBody(912, { ...draftFromReview(reviewData), groupKey: '  가나대학 장학금 안내 ', memberIds: [512, 912, 512] }, 3, 'DRAFT')
  assert.deepEqual(body, {
    draftVersion: 3, decision: 'DRAFT', groupKey: '가나대학 장학금 안내', memberIds: [512], academicYear: 2026,
    yearPrimary: false, searchable: true,
    notes: { afterReviewed: true, beforeReviewed: true, tables: { 1: { after: [1, 2], before: [] } } },
  })
  const none = buildDraftBody(912, { ...draftFromReview(reviewData), groupKey: '   ', yearPrimary: true }, 4, 'APPROVE')
  assert.equal(none.groupKey, null)
  assert.deepEqual(none.memberIds, [])
  assert.equal(none.yearPrimary, false)
  assert.equal(none.decision, 'APPROVE')
})

test('초안 본문의 주석은 서버 칸만: 확인함 표(checkedTables)는 보내지 않는다', () => {
  const draft = {
    ...draftFromReview(reviewData),
    notes: { afterReviewed: true, beforeReviewed: false, tables: { 1: { after: [1], before: [] } }, checkedTables: [1] },
  }
  assert.deepEqual(buildDraftBody(912, draft, 3, 'DRAFT').notes, {
    afterReviewed: true, beforeReviewed: false, tables: { 1: { after: [1], before: [] } },
  })
  assert.equal(buildDraftBody(912, { ...draft, notes: null }, 3, 'DRAFT').notes, null)
})

test('초안 본문: 학년도가 없으면 대표 문서를 보내지 않는다', () => {
  const body = buildDraftBody(912, { ...draftFromReview(reviewData), academicYear: null, yearPrimary: true }, 3, 'DRAFT')
  assert.equal(body.yearPrimary, false)
})

test('초안 충돌: 코드가 있으면 코드로, 없으면 409로 가른다', () => {
  assert.equal(isStaleDraftError({ status: 409, code: 'REVIEW_DRAFT_STALE' }), true)
  assert.equal(isStaleDraftError({ status: 409, code: 'CHANGE_IN_PROGRESS' }), false)
  assert.equal(isStaleDraftError({ status: 409, code: null }), true)
  assert.equal(isStaleDraftError({ status: 400 }), false)
  assert.equal(isStaleDraftError(null), false)
})

test('저장 오류: 판 어긋남은 stale, 원본 없음(409 ORIGINAL_FILE_MISSING)은 다시 저장 대신 새로 불러오기', () => {
  assert.equal(saveErrorState({ status: 409, code: 'REVIEW_DRAFT_STALE', message: 'x' }).status, 'stale')
  const blocked = saveErrorState({ status: 409, code: 'ORIGINAL_FILE_MISSING', message: '원본이 없습니다.' })
  assert.equal(blocked.status, 'blocked')
  assert.equal(blocked.error, '원본 파일이 없어 표 주석을 바꿀 수 없어요. 새로 불러와 주세요.')
  assert.equal(saveErrorState({ status: 409, data: { code: 'ORIGINAL_FILE_MISSING' } }).status, 'blocked')
  assert.deepEqual(saveErrorState({ status: 500, message: '서버 오류' }), { status: 'error', error: '서버 오류' })
})
