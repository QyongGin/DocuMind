// 「묶음」 섹션 자리(명세 9-4절). 묶음 목록만 읽어 보인다. 묶음 상세와 묶음 작업은 이 파일을 바꿔 채운다.
import { useEffect, useState } from 'react'
import { listDocumentGroups } from '../../../services/documentGroupApi.js'
import './admin-groups.css'

export default function GroupsSection() {
  const [state, setState] = useState({ status: 'loading', groups: [], error: '' })

  const [reloadKey, setReloadKey] = useState(0)

  // 상태는 응답이 온 뒤에만 바꾼다(처음과 「다시 시도」 때 이미 「불러오는 중」)
  useEffect(() => {
    let cancelled = false
    listDocumentGroups()
      .then((data) => {
        if (!cancelled) setState({ status: 'done', groups: Array.isArray(data?.groups) ? data.groups : [], error: '' })
      })
      .catch((error) => {
        if (!cancelled) setState({ status: 'error', groups: [], error: error.message })
      })
    return () => {
      cancelled = true
    }
  }, [reloadKey])

  const retry = () => {
    setState({ status: 'loading', groups: [], error: '' })
    setReloadKey((current) => current + 1)
  }

  return (
    <section className="admin-view admin-groups" aria-labelledby="admin-groups-title">
      <div className="admin-section__header">
        <div>
          <p>Groups</p>
          <h1 id="admin-groups-title">묶음 관리</h1>
        </div>
      </div>

      {state.status === 'loading' && <p className="groups-state">묶음을 불러오는 중이에요.</p>}
      {state.status === 'error' && (
        <div className="groups-state groups-state--error">
          <p>{state.error}</p>
          <button type="button" className="groups-button" onClick={retry}>
            다시 시도
          </button>
        </div>
      )}
      {state.status === 'done' && state.groups.length === 0 && (
        <p className="groups-state">아직 묶음이 없어요. 문서 검토에서 만들 수 있어요.</p>
      )}
      {state.status === 'done' && state.groups.length > 0 && (
        <ul className="groups-list">
          {state.groups.map((group) => (
            <li key={group.groupKey}>
              <strong>{group.groupKey}</strong>
              <span>문서 {group.documentCount}개</span>
              {group.years?.length > 0 && <span>{group.years.join(', ')}학년도</span>}
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
