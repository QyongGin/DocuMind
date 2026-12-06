// 문서 관리 목록의 상태 글자와 거르기(관리자 문서 등록 기능 명세 9-2절). 순수 함수만 둔다.

export const REVIEW_STATUS_LABELS = {
  PENDING: '검토 대기',
  APPROVED: '승인',
  REJECTED: '승인 안 함',
}

// 검토 상태 글자. NULL(이 기능 전에 올린 문서)은 표시하지 않는다
export function reviewStatusLabel(reviewStatus) {
  return REVIEW_STATUS_LABELS[reviewStatus] ?? ''
}

// 행에 보일 상태 글자 하나. 처리 중과 실패가 검토 상태보다 먼저고, 후보(추천)를 만드는 중이거나 실패했으면 그것을 보인다
export function documentStatusText(document, { candidatesRunning = false, candidatesFailed = false } = {}) {
  if (document?.processingStatus === 'PROCESSING') return '처리 중'
  if (document?.processingStatus === 'FAILED') return '처리 실패'
  if (candidatesRunning) return '추천 만드는 중'
  if (candidatesFailed) return '추천 실패'
  return reviewStatusLabel(document?.reviewStatus)
}

export function groupLabel(document) {
  const groupKey = typeof document?.groupKey === 'string' ? document.groupKey.trim() : ''
  return groupKey || '묶음 없음'
}

export function academicYearLabel(document) {
  return Number.isInteger(document?.academicYear) ? `${document.academicYear}학년도` : '학년도 없음'
}

// 가장 최근 반영이 DB와 색인을 어긋나게 남겼는가(명세 9-2절 doc-5)
export function hasIndexMismatch(document) {
  return document?.lastChangeStatus === 'MISMATCH'
}

export const DOCUMENT_FILTERS = [
  { id: 'all', label: '전체' },
  { id: 'pending', label: '검토 대기' },
  { id: 'rejected', label: '승인 안 함' },
  { id: 'stored', label: '원본 있음' },
]

const FILTER_TESTS = {
  all: () => true,
  pending: (document) => document.reviewStatus === 'PENDING',
  rejected: (document) => document.reviewStatus === 'REJECTED',
  stored: (document) => document.hasStoredFile === true,
}

// 칩(filter), 이름 찾기(query), 카테고리(category, '전체'면 거르지 않음)로 거른다
export function filterDocuments(documents, { filter = 'all', query = '', category = '전체' } = {}) {
  const test = FILTER_TESTS[filter] ?? FILTER_TESTS.all
  const needle = query.trim().toLowerCase()
  return (documents ?? []).filter((document) => {
    if (!test(document)) return false
    if (category !== '전체' && (document.categoryName || '미분류') !== category) return false
    if (needle && !(document.originalName ?? '').toLowerCase().includes(needle)) return false
    return true
  })
}

// 검토 대기 문서 가운데 가장 오래된 것(「검토하기」가 여는 문서). 없으면 null
export function oldestPendingDocument(documents) {
  const pending = (documents ?? []).filter((document) => document.reviewStatus === 'PENDING')
  if (pending.length === 0) return null
  return pending.reduce((oldest, document) =>
    String(document.createdAt ?? '') < String(oldest.createdAt ?? '') ? document : oldest,
  )
}

export function countPendingDocuments(documents) {
  return (documents ?? []).filter((document) => document.reviewStatus === 'PENDING').length
}

// 「승인 안 함」은 검토 대기 문서만 할 수 있다(그 밖의 상태에서는 backend가 400)
export function canRejectReview(document) {
  return document?.reviewStatus === 'PENDING'
}
