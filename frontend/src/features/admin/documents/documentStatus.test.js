import assert from 'node:assert/strict'
import test from 'node:test'
import {
  academicYearLabel,
  canRejectReview,
  countPendingDocuments,
  documentStatusText,
  filterDocuments,
  groupLabel,
  hasIndexMismatch,
  oldestPendingDocument,
  reviewStatusLabel,
} from './documentStatus.js'

// 데이터는 지어낸 학교(가나대학)다
const documents = [
  { id: 912, originalName: '가나대학_2026학년도_장학금_안내.pdf', categoryName: '장학', reviewStatus: 'PENDING',
    processingStatus: 'READY', hasStoredFile: true, createdAt: '2026-12-06T14:20:11' },
  { id: 913, originalName: '가나대학_기숙사_안내.hwp', categoryName: null, reviewStatus: 'PENDING',
    processingStatus: 'READY', hasStoredFile: true, createdAt: '2026-12-01T09:00:00' },
  { id: 620, originalName: '가나대학_2026_학사일정.pdf', categoryName: '학사', reviewStatus: 'APPROVED',
    processingStatus: 'READY', hasStoredFile: true, groupKey: '가나대학 학사일정', academicYear: 2026,
    lastChangeStatus: 'MISMATCH', createdAt: '2026-01-05T09:12:00' },
  { id: 590, originalName: '가나대학_2025_학사일정.pdf', categoryName: '학사', reviewStatus: null,
    processingStatus: 'READY', hasStoredFile: false, createdAt: '2025-01-07T10:00:00' },
  { id: 488, originalName: '가나대학_동아리_모집.docx', categoryName: null, reviewStatus: 'REJECTED',
    processingStatus: 'READY', hasStoredFile: true, createdAt: '2026-11-20T16:45:00' },
]

test('검토 상태 글자: NULL은 표시하지 않는다', () => {
  assert.equal(reviewStatusLabel('PENDING'), '검토 대기')
  assert.equal(reviewStatusLabel('APPROVED'), '승인')
  assert.equal(reviewStatusLabel('REJECTED'), '승인 안 함')
  assert.equal(reviewStatusLabel(null), '')
  assert.equal(reviewStatusLabel(undefined), '')
})

test('행 상태 글자: 처리 상태가 먼저, 다음 추천, 다음 검토 상태', () => {
  const pending = { reviewStatus: 'PENDING', processingStatus: 'READY' }
  assert.equal(documentStatusText({ ...pending, processingStatus: 'PROCESSING' }, { candidatesRunning: true }), '처리 중')
  assert.equal(documentStatusText({ ...pending, processingStatus: 'FAILED' }), '처리 실패')
  assert.equal(documentStatusText(pending, { candidatesRunning: true }), '추천 만드는 중')
  assert.equal(documentStatusText(pending, { candidatesFailed: true }), '추천 실패')
  assert.equal(documentStatusText(pending), '검토 대기')
  assert.equal(documentStatusText({ reviewStatus: null, processingStatus: 'READY' }), '')
})

test('묶음과 학년도 글자', () => {
  assert.equal(groupLabel({ groupKey: '가나대학 학사일정' }), '가나대학 학사일정')
  assert.equal(groupLabel({ groupKey: '  ' }), '묶음 없음')
  assert.equal(groupLabel({ groupKey: null }), '묶음 없음')
  assert.equal(academicYearLabel({ academicYear: 2026 }), '2026학년도')
  assert.equal(academicYearLabel({ academicYear: null }), '학년도 없음')
})

test('색인 어긋남은 가장 최근 반영 상태가 MISMATCH일 때만', () => {
  assert.equal(hasIndexMismatch(documents[2]), true)
  assert.equal(hasIndexMismatch({ lastChangeStatus: 'APPLIED' }), false)
  assert.equal(hasIndexMismatch({ lastChangeStatus: null }), false)
})

test('칩으로 거른다', () => {
  const ids = (filter) => filterDocuments(documents, { filter }).map((document) => document.id)
  assert.deepEqual(ids('all'), [912, 913, 620, 590, 488])
  assert.deepEqual(ids('pending'), [912, 913])
  assert.deepEqual(ids('rejected'), [488])
  assert.deepEqual(ids('stored'), [912, 913, 620, 488])
  assert.deepEqual(ids('모르는 칩'), [912, 913, 620, 590, 488])
})

test('이름 찾기와 카테고리를 칩과 함께 건다', () => {
  const ids = (options) => filterDocuments(documents, options).map((document) => document.id)
  assert.deepEqual(ids({ query: '학사일정' }), [620, 590])
  assert.deepEqual(ids({ query: '  학사일정 ', filter: 'stored' }), [620])
  assert.deepEqual(ids({ category: '미분류' }), [913, 488])
  assert.deepEqual(ids({ category: '학사', filter: 'pending' }), [])
})

test('검토 대기 수와 가장 오래된 대기 문서', () => {
  assert.equal(countPendingDocuments(documents), 2)
  assert.equal(oldestPendingDocument(documents).id, 913)
  assert.equal(oldestPendingDocument([documents[2]]), null)
  assert.equal(countPendingDocuments(null), 0)
})

test('「승인 안 함」은 검토 대기 문서에서만 (backend는 그 밖의 상태에서 400)', () => {
  assert.equal(canRejectReview({ reviewStatus: 'PENDING' }), true)
  for (const reviewStatus of ['APPROVED', 'REJECTED', null, undefined]) {
    assert.equal(canRejectReview({ reviewStatus }), false, String(reviewStatus))
  }
  assert.equal(canRejectReview(null), false)
})
