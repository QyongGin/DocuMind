import { adminRequest } from './adminRequest.js'

// 문서 API. 모두 관리자 권한이다. adminRequest가 토큰을 붙이고, 개발 서버 모의 모드에서는 예시 응답을 준다

export async function listDocuments() {
  return adminRequest('/documents', { method: 'GET' })
}

// 출처 정보(원래 주소·게시일·학년도)는 선택이다. 값이 있는 칸만 보낸다(#126)
// 화면에서 올린 문서는 검토 모드(review=true)로 보낸다: 검색 제외로 색인되고 검토 대기가 된다
export async function uploadDocument(file, { categoryId, sourceUrl, sourcePostedAt, academicYear, review = true } = {}) {
  const formData = new FormData()
  formData.append('file', file)
  formData.append('review', review ? 'true' : 'false')
  const optionalFields = { categoryId, sourceUrl, sourcePostedAt, academicYear }
  Object.entries(optionalFields).forEach(([name, value]) => {
    const text = value == null ? '' : String(value).trim()
    if (text) {
      formData.append(name, text)
    }
  })

  return adminRequest('/documents', {
    method: 'POST',
    body: formData,
    timeoutMs: 0,
  })
}

export async function listDocumentChunks(id) {
  return adminRequest(`/documents/${id}/chunks`, { method: 'GET' })
}

export async function getDocumentProgress(id) {
  return adminRequest(`/documents/${id}/progress`, { method: 'GET' })
}

export async function deleteDocument(id) {
  return adminRequest(`/documents/${id}`, { method: 'DELETE' })
}
