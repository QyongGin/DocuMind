// 묶음 작업 다섯의 요청 본문(관리자 문서 등록 기능 명세 6-3절 13번). 미리 보기(12번)와 반영(13번)이 같은 본문을 쓴다.
// 화면 입력(글자)을 받아 서버가 받는 모양으로 바꾸고, 보내기 전에 걸러낼 문제를 글로 돌려준다.

// 작업 시트 제목. RENAME은 화면에서만 쓰는 이름이고 요청은 MERGE다
export const CHANGE_SHEET_TITLES = {
  MOVE: '다른 묶음으로 옮기기',
  SPLIT: '새 묶음으로 나누기',
  YEAR: '학년도 고치기',
  MERGE: '묶음 합치기',
  RENAME: '묶음 이름 고치기',
}

export const GROUP_KEY_MAX = 200
export const YEAR_MIN = 1990
export const YEAR_MAX = 2100

// 묶음 이름은 앞뒤 공백을 뺀 글자. 비면 null(묶음 없음)
export function normalizeGroupKey(value) {
  if (value == null) return null
  const text = String(value).trim()
  return text === '' ? null : text
}

// 학년도 칸: 비면 null, 정수 글자면 수, 그 밖은 NaN(검사에서 막음)
export function normalizeYear(value) {
  if (value == null) return null
  const text = String(value).trim()
  if (text === '') return null
  return /^\d+$/.test(text) ? Number(text) : Number.NaN
}

function uniqueIds(ids) {
  return [...new Set((ids ?? []).map(Number).filter(Number.isInteger))]
}

function uniqueKeys(keys) {
  return [...new Set((keys ?? []).map(normalizeGroupKey).filter(Boolean))]
}

function idOrNull(value) {
  if (value == null || value === '') return null
  const id = Number(value)
  return Number.isInteger(id) ? id : null
}

// MOVE: 문서를 다른 묶음으로. 빈 이름이면 묶음에서 뺀다(toGroupKey: null을 열쇠째 보냄)
export function buildMoveChange({ documentIds, toGroupKey }) {
  return { type: 'MOVE', documentIds: uniqueIds(documentIds), toGroupKey: normalizeGroupKey(toGroupKey) }
}

// MERGE: 여러 묶음을 하나로. 받는 묶음이 from에 있어도 된다(명세 예시)
export function buildMergeChange({ fromGroupKeys, toGroupKey }) {
  return { type: 'MERGE', fromGroupKeys: uniqueKeys(fromGroupKeys), toGroupKey: normalizeGroupKey(toGroupKey) }
}

// 이름 고치기: from 하나에 새 이름인 MERGE(명세 13번 표)
export function buildRenameChange({ groupKey, newGroupKey }) {
  return buildMergeChange({ fromGroupKeys: [groupKey], toGroupKey: newGroupKey })
}

// SPLIT: 묶음 일부를 새 묶음으로
export function buildSplitChange({ groupKey, documentIds, newGroupKey }) {
  return {
    type: 'SPLIT',
    groupKey: normalizeGroupKey(groupKey),
    documentIds: uniqueIds(documentIds),
    newGroupKey: normalizeGroupKey(newGroupKey),
  }
}

// PRIMARY: 한 해의 대표 문서. documentId: null이면 대표를 푼다
export function buildPrimaryChange({ groupKey, academicYear, documentId }) {
  return {
    type: 'PRIMARY',
    groupKey: normalizeGroupKey(groupKey),
    academicYear: normalizeYear(academicYear),
    documentId: idOrNull(documentId),
  }
}

// YEAR: 학년도 고치기. 빈 칸이면 비운다(null)
export function buildYearChange({ documentId, academicYear }) {
  return { type: 'YEAR', documentId: idOrNull(documentId), academicYear: normalizeYear(academicYear) }
}

function nameProblem(groupKey) {
  return groupKey != null && groupKey.length > GROUP_KEY_MAX ? `묶음 이름은 ${GROUP_KEY_MAX}자까지예요.` : null
}

function yearProblem(year, { required = false } = {}) {
  if (year == null) return required ? '학년도를 넣어 주세요.' : null
  return Number.isInteger(year) && year >= YEAR_MIN && year <= YEAR_MAX
    ? null
    : `학년도는 ${YEAR_MIN}~${YEAR_MAX} 사이로 넣어 주세요.`
}

// 보내기 전에 막을 문제. 없으면 null. 서버도 같은 것을 400 GROUP_CHANGE_INVALID로 막는다
export function groupChangeProblem(change, { existingGroupKeys = [] } = {}) {
  switch (change?.type) {
    case 'MOVE':
      if (change.documentIds.length === 0) return '문서를 골라 주세요.'
      return nameProblem(change.toGroupKey)
    case 'MERGE':
      if (change.fromGroupKeys.length === 0) return '합칠 묶음을 골라 주세요.'
      if (change.toGroupKey == null) return '묶음 이름을 넣어 주세요.'
      if (change.fromGroupKeys.length === 1 && change.fromGroupKeys[0] === change.toGroupKey) return '지금 이름과 같아요.'
      return nameProblem(change.toGroupKey)
    case 'SPLIT':
      if (change.documentIds.length === 0) return '문서를 골라 주세요.'
      if (change.newGroupKey == null) return '새 묶음 이름을 넣어 주세요.'
      if (existingGroupKeys.includes(change.newGroupKey)) return '이미 있는 묶음 이름이에요.'
      return nameProblem(change.newGroupKey)
    case 'PRIMARY':
      if (change.groupKey == null) return '묶음을 골라 주세요.'
      return yearProblem(change.academicYear, { required: true })
    case 'YEAR':
      if (change.documentId == null) return '문서를 골라 주세요.'
      return yearProblem(change.academicYear)
    default:
      return '모르는 작업이에요.'
  }
}
