import { adminRequest, toQuery } from './adminRequest.js'

// 반영 기록, 되돌리기, 검사, 색인 맞추기 API(관리자 문서 등록 기능 명세 6-4절 14~16번, 6-5절 17~19번).
// 검토 화면과 묶음 관리 화면이 함께 쓴다.

// 14. 반영 하나(진행을 보일 때 1초마다 읽는다)
export async function getChange(changeId) {
  return adminRequest(`/admin/changes/${changeId}`, { method: 'GET' })
}

// 15. 최근 반영 목록(최신순)
export async function listChanges({ documentId, groupKey, page = 0, size = 20 } = {}) {
  return adminRequest(`/admin/changes${toQuery({ documentId, groupKey, page, size })}`, { method: 'GET' })
}

// 16. 되돌리기(비동기). 응답 { changeId, status, revertsChangeId }
export async function revertChange(changeId) {
  return adminRequest(`/admin/changes/${changeId}/revert`, { method: 'POST' })
}

// 17. 검사 시작. 응답 { checkId, status }
// check는 { scope: 'DOCUMENT' | 'GROUP' | 'ALL', groupKey, documentId, items }. items를 비우면 여덟 모두
export async function runCheck(check) {
  return adminRequest('/admin/checks', {
    method: 'POST',
    body: check,
  })
}

// 18. 검사 결과(명세 8절 모양). status가 RUNNING이면 1초마다 다시 읽는다
export async function getCheck(checkId) {
  return adminRequest(`/admin/checks/${checkId}`, { method: 'GET' })
}

// 19. 색인을 DB 값에 맞추기(1~200문서). 응답 { changeId, status }
export async function syncIndex(documentIds) {
  return adminRequest('/admin/index-sync', {
    method: 'POST',
    body: { documentIds },
  })
}
