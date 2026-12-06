import { adminRequest, toQuery } from './adminRequest.js'

// 묶음 API(관리자 문서 등록 기능 명세 6-3절 10~13번).

// 10. 묶음 목록. 응답 { total, groups: [{ groupKey, documentCount, years, multiDocYears, missingYearCount, pendingCount }] }
export async function listDocumentGroups({ q, page = 0, size = 50 } = {}) {
  return adminRequest(`/admin/document-groups${toQuery({ q, page, size })}`, { method: 'GET' })
}

// 11. 묶음 하나. 묶음 이름에 /가 들 수 있어 쿼리로 보낸다. 응답 { groupKey, documents, tabs }
export async function getDocumentGroup(groupKey) {
  return adminRequest(`/admin/document-groups/detail${toQuery({ groupKey })}`, { method: 'GET' })
}

// 12. 묶음 작업 미리 보기. change는 13번과 같은 본문(type: MOVE, MERGE, SPLIT, PRIMARY, YEAR)
export async function previewGroupChange(change) {
  return adminRequest('/admin/document-groups/changes/preview', {
    method: 'POST',
    body: change,
  })
}

// 13. 묶음 작업 반영(비동기). 응답 { changeId, status, method }
export async function applyGroupChange(change) {
  return adminRequest('/admin/document-groups/changes', {
    method: 'POST',
    body: change,
  })
}
