import { adminRequest } from './adminRequest.js'

// 문서 검토 API(관리자 문서 등록 기능 명세 6-1절 3번, 6-2절 4~9번).
// 응답은 ApiResponse의 data만 돌려준다. 칸 이름은 명세 응답 예시 그대로다.

// 3. 원본이 없는 기존 문서에 원본 붙이기. 응답 { documentId, hasStoredFile }
export async function uploadOriginalFile(documentId, file) {
  const formData = new FormData()
  formData.append('file', file)
  return adminRequest(`/admin/documents/${documentId}/file`, {
    method: 'POST',
    body: formData,
    timeoutMs: 0,
  })
}

// 4. 후보 만들기(비동기). 응답 { reviewId, candidatesStatus }
export async function createReviewCandidates(documentId, method = 'RULE') {
  return adminRequest(`/admin/documents/${documentId}/review/candidates`, {
    method: 'POST',
    body: { method },
  })
}

// 5. 검토 화면 전체. 응답 { document, current, review, tables, tablesError?, editable }
export async function getDocumentReview(documentId) {
  return adminRequest(`/admin/documents/${documentId}/review`, { method: 'GET' })
}

// 6. 초안 저장과 결정. draft는 { draftVersion, decision, groupKey, memberIds, academicYear, yearPrimary, searchable, notes }
export async function saveDocumentReview(documentId, draft) {
  return adminRequest(`/admin/documents/${documentId}/review`, {
    method: 'PUT',
    body: draft,
  })
}

// 7. 지금 초안을 반영하면 해 탭이 어떻게 되나(명세 6-7절 모양)
export async function previewDocumentReview(documentId) {
  return adminRequest(`/admin/documents/${documentId}/review/preview`, { method: 'POST' })
}

// 8. 반영(비동기). 응답 { changeId, status, method, documents }
export async function applyDocumentReview(documentId) {
  return adminRequest(`/admin/documents/${documentId}/review/apply`, { method: 'POST' })
}

// 9. 지난 판 대장 받기(저장하지 않음). 응답 { fromDocumentId, fromAcademicYear, tables, unmatchedTables }
export async function getInheritedNotes(documentId, fromDocumentId) {
  return adminRequest(
    `/admin/documents/${documentId}/review/inherit?fromDocumentId=${encodeURIComponent(fromDocumentId)}`,
    { method: 'GET' },
  )
}
