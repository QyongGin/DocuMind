// 묶음 관리 화면이 보일 글자와 셈(명세 9-4절, 9-3-4절). 그리기 컴포넌트와 데이터 컴포넌트가 함께 쓴다.

// 미리 보기 경고 코드(명세 6-7절)마다 서버 문구가 없을 때 쓸 글. YEAR_MISSING은 문서마다 하나(documentId)다
function fallbackWarning(warning, documentNames) {
  switch (warning?.code) {
    case 'MULTI_MATCH_IN_YEAR':
      return `${warning.academicYear ?? '같은 '}학년도에 문서가 여럿이에요. 대표 문서를 고르세요.`
    case 'YEAR_MISSING': {
      const name = warning.documentId != null ? documentNames?.[warning.documentId] ?? `문서 ${warning.documentId}` : null
      return name ? `${name}에 학년도가 없어요.` : `${warning.groupKey ?? '묶음'}에 학년도가 빈 문서가 있어요.`
    }
    case 'GROUP_EMPTIED':
      return `${warning.groupKey ?? '묶음'}에 문서가 하나만 남아요.`
    default:
      return warning?.code ?? '확인할 것이 있어요.'
  }
}

export function warningText(warning, documentNames) {
  return warning?.message || fallbackWarning(warning, documentNames)
}

// 미리 보기 시트의 큰 숫자와 빨간 글. 해 탭 증감 = 생기는 표 수 − 사라지는 표 수
export function summarizePreview(preview, documentNames) {
  const gainedCount = preview?.gained?.length ?? 0
  const lostCount = preview?.lost?.length ?? 0
  const net = gainedCount - lostCount
  const sign = net > 0 ? '+' : net < 0 ? '−' : ''
  return {
    gainedCount,
    lostCount,
    net,
    netLabel: `해 탭 ${sign}${Math.abs(net)}`,
    lostLabel: lostCount > 0 ? `사라지는 표 ${lostCount}개` : null,
    warnings: (preview?.warnings ?? []).map((warning) => warningText(warning, documentNames)),
  }
}

// 반영이 끝난 뒤 한 줄. 반영 기록의 preview는 미리 보기 응답 전체(gained, lost는 표 목록)다
export function appliedText(change) {
  const { gainedCount, lostCount } = summarizePreview(change?.preview)
  return `반영했어요. 해 탭 생김 ${gainedCount}, 사라짐 ${lostCount}`
}

// 같은 해 문서가 여럿인데 대표 문서가 없는 해. 대표를 고른 해는 해 탭이 뜨므로 할 일에서 뺀다
export function unresolvedYears(group) {
  return (group?.multiDocYears ?? []).filter((year) => year.primaryDocumentId == null)
}

export function countMultiDocGroups(groups) {
  return (groups ?? []).filter((group) => unresolvedYears(group).length > 0).length
}

// 칩 거르기: 같은 해 여럿(대표 없음), 학년도 빈 문서. 둘 다 켜면 둘 다 맞는 묶음
export function filterGroups(groups, { multiOnly = false, missingYearOnly = false } = {}) {
  return (groups ?? []).filter((group) => {
    if (multiOnly && unresolvedYears(group).length === 0) return false
    if (missingYearOnly && !(group.missingYearCount > 0)) return false
    return true
  })
}

// 목록 행의 경고 글(같은 해 여럿, 학년도 빔)
export function groupWarnings(group) {
  const warnings = unresolvedYears(group).map((year) => `${year.academicYear}학년도 문서 ${year.documentCount}개`)
  if (group?.missingYearCount > 0) warnings.push(`학년도 빈 문서 ${group.missingYearCount}개`)
  return warnings
}

// 묶음 상세의 문서를 해마다 묶는다. 학년도 큰 순, 빈 학년도는 맨 아래(같은 해로 치지 않음).
// 한 해 안에서는 대표 문서 먼저, 그다음 문서 번호 순
export function yearRows(documents) {
  const byYear = new Map()
  const noYear = []
  for (const document of documents ?? []) {
    if (document.academicYear == null) {
      noYear.push(document)
      continue
    }
    if (!byYear.has(document.academicYear)) byYear.set(document.academicYear, [])
    byYear.get(document.academicYear).push(document)
  }
  const order = (a, b) => Number(Boolean(b.yearPrimary)) - Number(Boolean(a.yearPrimary)) || a.documentId - b.documentId
  const rows = [...byYear.entries()]
    .sort(([a], [b]) => b - a)
    .map(([academicYear, items]) => {
      const sorted = [...items].sort(order)
      return {
        academicYear,
        documents: sorted,
        multi: sorted.length > 1,
        primaryDocumentId: sorted.find((item) => item.yearPrimary)?.documentId ?? null,
      }
    })
  if (noYear.length > 0) {
    rows.push({ academicYear: null, documents: [...noYear].sort(order), multi: false, primaryDocumentId: null })
  }
  return rows
}

export { tabReasonText } from '../tabReasons.js'

const CHANGE_KINDS = {
  REVIEW: '검토 반영',
  MOVE: '옮기기',
  MERGE: '합치기',
  SPLIT: '나누기',
  PRIMARY: '대표 문서',
  YEAR: '학년도',
  REVERT: '되돌리기',
  IMPORT: '대장 넣기',
  INDEX_SYNC: '색인 맞추기',
}

const CHANGE_STATUSES = {
  APPLYING: '반영 중',
  APPLIED: '반영됨',
  FAILED: '실패',
  MISMATCH: '색인 어긋남',
  REVERTED: '되돌림',
}

export function changeKindLabel(kind) {
  return CHANGE_KINDS[kind] ?? kind
}

export function changeStatusLabel(status) {
  return CHANGE_STATUSES[status] ?? status
}

// 되돌리기 버튼 대신 보일 까닭. 서버가 준 revertBlockedReason 코드(명세 5-4절)를 글로 바꾼다
const REVERT_BLOCKED = {
  KIND_NOT_REVERTIBLE: '되돌리지 않는 종류예요.',
  APPLYING: '반영하고 있어요.',
  ALREADY_REVERTED: '이미 되돌렸어요.',
  FAILED: '실패해서 바뀐 것이 없어요.',
  MISMATCH: '색인을 먼저 맞춰 주세요.',
  NOT_LATEST: '더 최근 반영이 있어요.',
}

export function revertBlockReason(change) {
  if (change?.revertible) return null
  return REVERT_BLOCKED[change?.revertBlockedReason] ?? '되돌릴 수 없어요.'
}

// 서버 오류 코드(명세 6-0절). 공통 요청 함수가 붙인 code를 먼저, 없으면 data.code
export function errorCode(error) {
  return error?.code ?? error?.data?.code ?? null
}

function errorDetail(error) {
  return error?.detail ?? error?.data?.detail ?? null
}

// 반영, 되돌리기 실패를 보일 글. 서버 문구에 할 일이나 막는 기록 번호를 붙인다
export function changeErrorText(error) {
  const message = error?.message || '요청을 처리하지 못했어요.'
  switch (errorCode(error)) {
    case 'CHANGE_IN_PROGRESS':
      return `${message} 끝난 뒤 다시 해 주세요.`
    case 'CHANGE_NOT_LATEST': {
      const blocking = errorDetail(error)?.blockingChangeId
      return blocking != null ? `${message} 막는 기록 #${blocking}` : message
    }
    default:
      return message
  }
}

// 색인이 DB와 어긋난 문서(마지막 반영 상태 MISMATCH)
export function mismatchDocumentIds(detail) {
  return (detail?.documents ?? [])
    .filter((document) => document.lastChangeStatus === 'MISMATCH')
    .map((document) => document.documentId)
}

// 최근 반영 목록 응답(명세 15번): { changes, total, page, size }
export function changeList(data) {
  return Array.isArray(data?.changes) ? data.changes : []
}
