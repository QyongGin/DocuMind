import { apiRequest } from './apiClient.js'

/**
 * 답에 붙은 표를 다른 해 판으로 바꿔 받는다(새 질문 없음).
 */
export async function getAnswerTable(messageId, { documentId, tableNumber }, { sessionKey, auth = false } = {}) {
  return apiRequest(`/chat/messages/${messageId}/tables/${documentId}/${tableNumber}`, {
    method: 'GET',
    auth,
    headers: sessionKey ? { 'X-Session-Key': sessionKey } : {},
  })
}
