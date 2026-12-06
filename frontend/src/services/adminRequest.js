import { apiRequest } from './apiClient.js'

// 관리자 문서 검토 API를 부르는 공통 길.
// 개발 서버에서 VITE_ADMIN_MOCK=true면 backend 대신 가나대학 예시 응답(adminMock.js)을 준다.
// import.meta.env.DEV는 운영 빌드에서 false로 박히므로 모의 모듈은 운영 묶음에 들어가지 않는다.
export async function adminRequest(path, options = {}) {
  // 조건을 함수로 감싸지 않고 직접 써야 운영 빌드가 이 갈래와 모의 모듈을 통째로 버린다
  if (import.meta.env.DEV && import.meta.env.VITE_ADMIN_MOCK === 'true') {
    const { mockAdminResponse } = await import('./adminMock.js')
    return mockAdminResponse(path, options)
  }
  return apiRequest(path, { auth: true, ...options })
}

export function toQuery(params) {
  const query = new URLSearchParams()
  Object.entries(params ?? {}).forEach(([name, value]) => {
    if (value != null && value !== '') {
      query.set(name, String(value))
    }
  })
  const text = query.toString()
  return text ? `?${text}` : ''
}
