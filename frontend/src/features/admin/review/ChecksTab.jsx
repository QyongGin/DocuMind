// 「검사」 탭(명세 9-3-3절). 그리기만 한다: 범위와 항목을 고르고, 결과 줄에서 고칠 곳으로 간다.
import { CHECK_ITEMS, CHECK_SCOPES, checkLabel, checkRowLinks, checkRowText, checkTargetText, NOTES_IMPORT_TEXT } from './reviewChecks.js'

const noop = () => {}

function ResultRow({ itemId, row, syncState, onOpenDocument, onOpenGroup, onSync }) {
  const links = checkRowLinks(row)
  const sync = links.syncDocumentId != null ? syncState[links.syncDocumentId] : null
  return (
    <li className="rev-check-row">
      <p className="rev-line">{checkRowText(itemId, row)}</p>
      {links.notesImport && <p className="rev-muted">{NOTES_IMPORT_TEXT}</p>}
      <div className="rev-actions">
        {links.documentIds.map((id) => (
          <button key={id} type="button" className="rev-button" onClick={() => onOpenDocument(id)}>
            문서 {id} 검토
          </button>
        ))}
        {links.groupKey && (
          <button type="button" className="rev-button" onClick={() => onOpenGroup(links.groupKey)}>
            묶음 보기
          </button>
        )}
        {links.syncDocumentId != null && (
          <button
            type="button"
            className="rev-button rev-button--danger"
            disabled={sync === 'running' || sync === 'done'}
            onClick={() => onSync(links.syncDocumentId)}
          >
            {sync === 'running' ? '맞추는 중' : sync === 'done' ? '맞추기 시작함' : '색인 맞추기'}
          </button>
        )}
      </div>
    </li>
  )
}

function ResultItem({ item, ...rowProps }) {
  const count = item.count ?? 0
  const label = checkLabel(item.item)
  if (item.level === 'SKIPPED') {
    return (
      <li className="rev-check-item">
        <div className="rev-check-item__head">
          <span>{label}</span>
          <span className="rev-muted">못 셈</span>
        </div>
        {item.reason && <p className="rev-muted">{item.reason}</p>}
      </li>
    )
  }
  if (count === 0 || !item.rows?.length) {
    return (
      <li className="rev-check-item">
        <div className="rev-check-item__head">
          <span>{label}</span>
          <span className="rev-muted">{count === 0 ? '없음' : `${count}건`}</span>
        </div>
      </li>
    )
  }
  return (
    <li className="rev-check-item">
      <details>
        <summary className="rev-check-item__head">
          <span>{label}</span>
          <strong className="rev-warn">{count}건</strong>
        </summary>
        <ul className="rev-check-rows">
          {item.rows.map((row, index) => (
            <ResultRow key={index} itemId={item.item} row={row} {...rowProps} />
          ))}
        </ul>
      </details>
    </li>
  )
}

export function ChecksTab({
  groupKey = null,
  scope,
  items,
  run = { status: 'idle', result: null, error: '' },
  syncState = {},
  onScopeChange = noop,
  onItemsChange = noop,
  onRun = noop,
  onOpenDocument = noop,
  onOpenGroup = noop,
  onSync = noop,
}) {
  const running = run.status === 'running'
  const progress = run.result?.progress
  const toggleItem = (id) => onItemsChange(items.includes(id) ? items.filter((item) => item !== id) : [...items, id])

  return (
    <div className="rev-tab">
      <div className="rev-block" data-guide="chk-1">
        <h3>범위</h3>
        <div className="rev-chips" role="group" aria-label="검사 범위">
          {CHECK_SCOPES.map((item) => (
            <button
              key={item.id}
              type="button"
              className={item.id === scope ? 'rev-chip rev-chip--on' : 'rev-chip'}
              aria-pressed={item.id === scope}
              disabled={running || (item.id === 'GROUP' && !groupKey)}
              onClick={() => onScopeChange(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>
      </div>

      <fieldset className="rev-block" data-guide="chk-2" disabled={running}>
        <legend>항목</legend>
        <div className="rev-check-grid">
          {CHECK_ITEMS.map((item) => (
            <label key={item.id} className="rev-option">
              <input type="checkbox" checked={items.includes(item.id)} onChange={() => toggleItem(item.id)} />
              <span>{item.label}</span>
            </label>
          ))}
        </div>
      </fieldset>

      <div className="rev-block" data-guide="chk-3">
        <button
          type="button"
          className="rev-button rev-button--primary"
          disabled={running || items.length === 0}
          onClick={onRun}
        >
          {running ? '검사하는 중' : run.result ? '다시 검사' : '검사하기'}
        </button>
        {running && progress?.total > 0 && (
          <p className="rev-muted">{progress.done} / {progress.total}</p>
        )}
        {run.status === 'error' && <p className="rev-error">{run.error}</p>}
      </div>

      {run.result?.items && (
        <section className="rev-block" data-guide="chk-4" aria-labelledby="rev-check-result-title">
          <h3 id="rev-check-result-title">결과{checkTargetText(run.result) ? `: ${checkTargetText(run.result)}` : ''}</h3>
          <ul className="rev-check-items">
            {run.result.items.map((item) => (
              <ResultItem
                key={item.item}
                item={item}
                syncState={syncState}
                onOpenDocument={onOpenDocument}
                onOpenGroup={onOpenGroup}
                onSync={onSync}
              />
            ))}
          </ul>
        </section>
      )}
    </div>
  )
}
