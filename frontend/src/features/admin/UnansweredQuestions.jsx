import { useEffect, useState } from 'react'
import { getUnansweredQuestions } from '../../services/chatAdminApi.js'
import { DevInfoPanel } from '../chat/DevInfoPanel.jsx'

// 관리자 '확인할 질문'(ADR-0052 결정 5): 거절 문장만 나간 답, 싫어요를 받은 답, 끊긴 답의 질문을 최근 것부터 보이고,
// 질문마다 까닭과 개발자 정보를 보인다
const PAGE_SIZE = 20
const REASON_FILTERS = [
  { id: 'all', label: '전체' },
  { id: 'refused', label: '거절' },
  { id: 'disliked', label: '싫어요' },
  { id: 'truncated', label: '끊김' },
]

// 한 답에 까닭이 여럿이면 모두 보인다
function reasonLabels(item) {
  return [item.refused && '거절', item.disliked && '싫어요', item.truncated && '끊김'].filter(Boolean)
}

function formatAskedAt(value) {
  const date = new Date(value)
  if (!value || Number.isNaN(date.getTime())) return ''
  return new Intl.DateTimeFormat('ko-KR', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

export function UnansweredQuestions() {
  const [items, setItems] = useState([])
  const [total, setTotal] = useState(0)
  const [nextPage, setNextPage] = useState(0)
  const [isLoading, setIsLoading] = useState(false)
  const [error, setError] = useState('')
  const [reason, setReason] = useState('all')

  const loadPage = async (page, pageReason = reason) => {
    setIsLoading(true)
    setError('')
    try {
      const result = await getUnansweredQuestions({ page, size: PAGE_SIZE, reason: pageReason })
      const pageItems = Array.isArray(result?.items) ? result.items : []
      setItems((prevItems) => (page === 0 ? pageItems : [...prevItems, ...pageItems]))
      setTotal(result?.total ?? 0)
      setNextPage(page + 1)
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setIsLoading(false)
    }
  }

  // 처음 한 번만 부른다. 거르기를 바꿀 때는 changeReason이 다시 부른다
  useEffect(() => {
    loadPage(0)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const changeReason = (nextReason) => {
    setReason(nextReason)
    loadPage(0, nextReason)
  }

  return (
    <section className="admin-view" aria-labelledby="admin-unanswered-title">
      <div className="admin-section__header">
        <div>
          <h1 id="admin-unanswered-title">확인할 질문 {total}개</h1>
        </div>
        <button type="button" className="admin-ghost-button" onClick={() => loadPage(0)} disabled={isLoading}>
          새로고침
        </button>
      </div>

      <div className="unanswered-filters" role="group" aria-label="까닭으로 거르기">
        {REASON_FILTERS.map((filter) => (
          <button
            key={filter.id}
            type="button"
            className={filter.id === reason ? 'filter-chip filter-chip--active' : 'filter-chip'}
            aria-pressed={filter.id === reason}
            onClick={() => changeReason(filter.id)}
          >
            {filter.label}
          </button>
        ))}
      </div>

      {error && <p className="admin-toast admin-toast--error">{error}</p>}
      {!error && !isLoading && items.length === 0 && <p className="unanswered-empty">확인할 질문이 없어요.</p>}

      {items.length > 0 && (
        <ol className="unanswered-list">
          {items.map((item) => (
            <li key={item.messageId} className="unanswered-item">
              <p className="unanswered-item__question">{item.question}</p>
              <p className="unanswered-item__meta">
                {reasonLabels(item).map((label) => (
                  <span key={label} className="unanswered-item__reason">{label}</span>
                ))}
                {formatAskedAt(item.askedAt)}
              </p>
              <DevInfoPanel messageId={item.messageId} className="unanswered-item__dev-info" />
            </li>
          ))}
        </ol>
      )}

      {items.length < total && (
        <button
          type="button"
          className="admin-ghost-button unanswered-more"
          onClick={() => loadPage(nextPage)}
          disabled={isLoading}
        >
          {isLoading ? '불러오는 중' : '더 보기'}
        </button>
      )}
    </section>
  )
}
