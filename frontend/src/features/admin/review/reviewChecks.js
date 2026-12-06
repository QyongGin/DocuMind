// 검사 탭 계산(관리자 문서 등록 기능 명세 8절, 9-3-3절). 순수 함수라 node --test로 시험한다.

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

const TAB_REASONS = {
  NO_YEAR: '학년도가 없어요',
  NO_GROUP: '묶음이 없어요',
  NO_OTHER_YEAR_DOC: '다른 해 문서가 없어요',
  NO_MATCH: '다른 해에 짝 표가 없어요',
  MULTI_MATCH_IN_YEAR: '한 해에 짝 표가 둘 이상이에요',
}

const INDEX_FIELDS = {
  GROUP_KEY: '묶음',
  ACADEMIC_YEAR: '학년도',
  SEARCH_EXCLUDED: '검색 제외',
  NOTES_REVIEWED: '주석 확인',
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
const listText = (values) => (values?.length ? values.join(', ') : '없음')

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
        + `: ${TAB_REASONS[row.reason] ?? row.reason ?? '탭이 안 떠요'}`
    case 'NOTES_MISSING':
      return `${docLabel(row.documentId)}: 못 찾은 줄 ${row.missing ?? 0}개`
    case 'NOTES_CHANGED':
      return `${docLabel(row.documentId)} 표 ${row.tableNumber}: 더함 ${row.added ?? 0}, 뺌 ${row.removed ?? 0}`
    case 'WEAK_MEMBERS':
      return `${docLabel(row.documentId)}: 다른 문서와 덜 비슷해요`
    case 'INDEX_MISMATCH':
      return `${docLabel(row.documentId)} ${INDEX_FIELDS[row.field] ?? row.field}: DB ${row.db ?? '없음'}, 색인 ${listText(row.index)}`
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
  }
}
