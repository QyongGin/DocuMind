// 검사 탭 계산(관리자 문서 등록 기능 명세 8절, 9-3-3절). 순수 함수라 node --test로 시험한다.
import { tabReasonText } from '../tabReasons.js'

export const CHECK_ITEMS = [
  { id: 'SAME_YEAR_MULTI', label: '같은 해 여러 문서' },
  { id: 'YEAR_MISSING', label: '학년도 빈 문서' },
  { id: 'TAB_TABLES', label: '해 탭이 뜨는 표' },
  { id: 'NOTES_MISSING', label: '못 찾은 주석 줄' },
  { id: 'NOTES_CHANGED', label: '주석이 바뀐 표' },
  { id: 'WEAK_MEMBERS', label: '약한 구성원' },
  { id: 'INDEX_MISMATCH', label: '색인 어긋남' },
  { id: 'DUPLICATE_CONTENT', label: '같은 내용' },
]

export const CHECK_SCOPES = [
  { id: 'DOCUMENT', label: '이 문서' },
  { id: 'GROUP', label: '이 묶음' },
  { id: 'ALL', label: '전체' },
]

const INDEX_FIELDS = {
  GROUP_KEY: '묶음',
  ACADEMIC_YEAR: '학년도',
  SEARCH_EXCLUDED: '검색 제외',
  NOTES_REVIEWED: '주석 확인',
  INDEX_MISSING: '색인에 없음',
}

export function checkLabel(itemId) {
  return CHECK_ITEMS.find((item) => item.id === itemId)?.label ?? itemId
}

export function defaultCheckScope(groupKey) {
  return groupKey?.trim() ? 'GROUP' : 'DOCUMENT'
}

// POST /api/admin/checks 본문(명세 6-5절 17번). 여덟 모두 고르면 items를 비운다
export function buildCheckRequest({ scope, documentId, groupKey, items }) {
  const picked = CHECK_ITEMS.map((item) => item.id).filter((id) => items.includes(id))
  return {
    scope,
    groupKey: scope === 'GROUP' ? groupKey?.trim() || null : null,
    documentId: scope === 'DOCUMENT' ? Number(documentId) : null,
    items: picked.length === CHECK_ITEMS.length ? [] : picked,
  }
}

const docLabel = (id) => `문서 ${id}`

// 결과 제목의 대상: backend target은 DOCUMENT면 문서 번호, GROUP이면 묶음 이름, ALL이면 null
export function checkTargetText(result) {
  if (!result) return ''
  if (result.scope === 'ALL') return '전체'
  if (result.scope === 'DOCUMENT') return result.target != null ? docLabel(result.target) : ''
  return result.target ?? ''
}
const listText = (values) => (values?.length ? values.map(valueText).join(', ') : '없음')
// 주석 확인(NOTES_REVIEWED)은 참과 거짓으로 온다
function valueText(value) {
  if (value === true) return '확인함'
  if (value === false) return '안 함'
  return value
}

// 주석 확인 어긋남에서 DB가 비어 있으면 색인을 맞추면 대장 효과가 사라진다. backend가 고침을 NOTES_IMPORT로 준다
export const NOTES_IMPORT_TEXT = '주석 대장을 먼저 넣어야 해요. 색인 맞추기는 넣은 뒤에 해요.'

// 결과 한 줄을 사람이 읽는 글로(명세 8절 rows 모양)
export function checkRowText(itemId, row) {
  switch (itemId) {
    case 'SAME_YEAR_MULTI':
      return `${row.groupKey} ${row.academicYear}학년도 문서 ${row.documentIds?.length ?? 0}개, 탭이 빠지는 표 ${row.tablesLosingTab ?? 0}개`
    case 'YEAR_MISSING':
      return `${docLabel(row.documentId)} ${row.groupKey ?? ''}`.trim()
        + (row.yearCandidates?.length ? `: 후보 ${row.yearCandidates.join(', ')}` : '')
    case 'TAB_TABLES':
      return `${docLabel(row.documentId)} 표 ${row.tableNumber} ${row.title ?? ''}`.trim()
        + `: ${row.reason ? tabReasonText(row.reason) : '탭이 안 떠요'}`
    case 'NOTES_MISSING':
      return `${docLabel(row.documentId)}: 못 찾은 줄 ${row.missing ?? 0}개`
    case 'NOTES_CHANGED':
      return `${docLabel(row.documentId)} 표 ${row.tableNumber}: 더함 ${row.added ?? 0}, 뺌 ${row.removed ?? 0}`
    case 'WEAK_MEMBERS':
      return `${docLabel(row.documentId)}: 다른 문서와 덜 비슷해요`
    case 'INDEX_MISMATCH':
      if (row.field === 'INDEX_MISSING') return `${docLabel(row.documentId)}: 색인에 이 문서가 없어요`
      return `${docLabel(row.documentId)} ${INDEX_FIELDS[row.field] ?? row.field}: DB ${row.db == null ? '없음' : valueText(row.db)}, 색인 ${listText(row.index)}`
    case 'DUPLICATE_CONTENT':
      return `내용 ${row.contentSha256}: 문서 ${listText(row.documentIds)}`
    default:
      return JSON.stringify(row)
  }
}

// 결과 한 줄에서 갈 곳: 문서 검토(번호들), 묶음 상세, 색인 맞추기
export function checkRowLinks(row) {
  const ids = [row.documentId, ...(row.documentIds ?? []), row.closestDocumentId]
    .filter((id) => id != null)
  return {
    documentIds: [...new Set(ids)],
    groupKey: row.groupKey ?? null,
    syncDocumentId: row.fix === 'INDEX_SYNC' ? row.documentId : null,
    notesImport: row.fix === 'NOTES_IMPORT',
  }
}

// 반영 뒤 알림에 붙일 한 줄. 볼 것이 있는 항목(WARN) 수를 센다
export function checkSummaryText(result) {
  if (!result) return ''
  if (result.status === 'FAILED') return '검사하지 못했어요.'
  const warn = (result.items ?? []).filter((item) => item.level === 'WARN').length
  return warn > 0 ? `검사에서 볼 것 ${warn}가지가 있어요.` : '검사에서 볼 것이 없어요.'
}
