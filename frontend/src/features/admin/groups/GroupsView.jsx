// 묶음 관리 화면을 그리기만 하는 컴포넌트(명세 9-4절). 데이터는 GroupsSection이 읽어 넘기고,
// 안내 섹션은 같은 컴포넌트를 가나대학 예시 데이터로 그려 data-guide 자리에 테두리를 얹는다.
import {
  changeKindLabel,
  changeStatusLabel,
  countMultiDocGroups,
  filterGroups,
  groupWarnings,
  mismatchDocumentIds,
  revertBlockReason,
  tabReasonText,
  yearRows,
} from './groupView.js'
import './admin-groups.css'
import { reviewStatusLabel } from '../documents/documentStatus.js'

function timeLabel(value) {
  if (!value) return ''
  const text = String(value)
  return `${text.slice(5, 10)} ${text.slice(11, 16)}`.trim()
}

function StateBlock({ status, errorText, onRetry, loadingText, emptyText, isEmpty }) {
  if (status === 'loading') return <p className="grp-state">{loadingText}</p>
  if (status === 'error') {
    return (
      <div className="grp-state grp-state--error">
        <p role="alert">{errorText}</p>
        {onRetry && <button type="button" className="grp-button" onClick={onRetry}>다시 시도</button>}
      </div>
    )
  }
  if (isEmpty) return <p className="grp-state">{emptyText}</p>
  return null
}

// grpm-1~3: 할 일, 찾기, 목록
export function GroupListView({
  groups = [],
  status = 'done',
  errorText = '',
  total = groups.length,
  query = '',
  filters = {},
  activeGroupKey = null,
  onQueryChange,
  onToggleFilter,
  onShowMultiFirst,
  onOpenGroup,
  onLoadMore,
  onRetry,
}) {
  const multiCount = countMultiDocGroups(groups)
  const filtered = filterGroups(groups, filters)

  return (
    <div className="grp-list-pane">
      {multiCount > 0 && (
        <div className="grp-todo" data-guide="grpm-1">
          <strong>같은 해 문서가 여럿인 묶음 {multiCount}</strong>
          <button type="button" className="grp-button grp-button--primary" onClick={onShowMultiFirst}>
            먼저 보기
          </button>
        </div>
      )}

      <div className="grp-filters" data-guide="grpm-2">
        <input
          type="search"
          className="grp-input"
          value={query}
          onChange={(event) => onQueryChange?.(event.target.value)}
          placeholder="묶음 이름 찾기"
          aria-label="묶음 이름 찾기"
        />
        <div className="grp-chips" role="group" aria-label="묶음 거르기">
          <button
            type="button"
            className={filters.multiOnly ? 'grp-chip grp-chip--active' : 'grp-chip'}
            aria-pressed={Boolean(filters.multiOnly)}
            onClick={() => onToggleFilter?.('multiOnly')}
          >
            같은 해 여럿
          </button>
          <button
            type="button"
            className={filters.missingYearOnly ? 'grp-chip grp-chip--active' : 'grp-chip'}
            aria-pressed={Boolean(filters.missingYearOnly)}
            onClick={() => onToggleFilter?.('missingYearOnly')}
          >
            학년도 빈 문서
          </button>
        </div>
      </div>

      <div className="grp-list" aria-label="묶음 목록" data-guide="grpm-3">
        <StateBlock
          status={status}
          errorText={errorText}
          onRetry={onRetry}
          loadingText="묶음을 불러오는 중이에요."
          emptyText={groups.length === 0 && !query ? '아직 묶음이 없어요. 문서 검토에서 만들 수 있어요.' : '맞는 묶음이 없어요.'}
          isEmpty={filtered.length === 0}
        />
        {status === 'done' && filtered.length > 0 && (
          <ul>
            {filtered.map((group) => {
              const warnings = groupWarnings(group)
              const active = group.groupKey === activeGroupKey
              return (
                <li key={group.groupKey}>
                  <button
                    type="button"
                    className={active ? 'grp-row grp-row--active' : 'grp-row'}
                    aria-current={active ? 'true' : undefined}
                    onClick={() => onOpenGroup?.(group.groupKey)}
                  >
                    <strong>{group.groupKey}</strong>
                    <span className="grp-row__meta">
                      문서 {group.documentCount}개
                      {group.years?.length > 0 && <> <span>{group.years.join(', ')}</span></>}
                      {group.pendingCount > 0 && <> <span>검토 대기 {group.pendingCount}</span></>}
                    </span>
                    {warnings.length > 0 && <span className="grp-row__warn">{warnings.join(', ')}</span>}
                  </button>
                </li>
              )
            })}
          </ul>
        )}
        {status === 'done' && total > groups.length && onLoadMore && (
          <button type="button" className="grp-button grp-more" onClick={onLoadMore}>더 보기</button>
        )}
      </div>
    </div>
  )
}

function DocumentLine({ document, checked, onToggle, primaryName, isPrimary, onPrimary, disabled }) {
  const status = reviewStatusLabel(document.reviewStatus)
  return (
    <li className="grp-doc">
      <label className="grp-doc__check">
        <input type="checkbox" checked={checked} onChange={() => onToggle?.(document.documentId)} disabled={disabled} />
        <span className="grp-doc__name">{document.originalName}</span>
      </label>
      <span className="grp-doc__meta">
        <span>표 {document.tableCount ?? 0}개</span>
        {document.searchExcluded && <span>검색 제외</span>}
        {status && <span>{status}</span>}
        {document.lastChangeStatus === 'MISMATCH' && <span className="grp-doc__warn">색인 어긋남</span>}
      </span>
      {primaryName && (
        <label className="grp-doc__primary">
          <input
            type="radio"
            name={primaryName}
            checked={isPrimary}
            onChange={() => onPrimary?.(document.documentId)}
            disabled={disabled}
          />
          대표
        </label>
      )}
    </li>
  )
}

// grpm-4~6: 묶음 하나, 작업 줄, 최근 반영
export function GroupDetailView({
  detail,
  status = 'done',
  errorText = '',
  changes = [],
  changesStatus = 'done',
  selectedIds = [],
  busy = false,
  syncing = false,
  revert = null,
  notice = null,
  onBack,
  onRetry,
  onToggleDocument,
  onPrimaryChange,
  onAction,
  onSyncIndex,
  onRevert,
  onConfirmRevert,
  onCancelRevert,
}) {
  const rows = yearRows(detail?.documents)
  const mismatchIds = mismatchDocumentIds(detail)
  const tabs = detail?.tabs
  const reasons = Object.entries(tabs?.reasons ?? {}).filter(([, count]) => count > 0)
  const selectedCount = selectedIds.length

  return (
    <div className={selectedCount > 0 ? 'grp-detail-pane grp-detail-pane--selecting' : 'grp-detail-pane'}>
      <div className="grp-detail-head">
        <button type="button" className="grp-button grp-back" onClick={onBack}>목록</button>
        <h2>{detail?.groupKey ?? ''}</h2>
      </div>

      {notice && (
        <p className={notice.tone === 'error' ? 'grp-notice grp-notice--error' : 'grp-notice'} role="status">{notice.text}</p>
      )}

      <StateBlock
        status={status}
        errorText={errorText}
        onRetry={onRetry}
        loadingText="묶음을 불러오는 중이에요."
        emptyText="이 묶음에 문서가 없어요."
        isEmpty={status === 'done' && rows.length === 0}
      />

      {status === 'done' && detail && (
        <>
          <div className="grp-detail" data-guide="grpm-4">
            {tabs && (
              <p className="grp-tabs">
                <strong>해 탭 뜨는 표 {tabs.tablesWithTabs}</strong>
                <span>안 뜨는 표 {tabs.tablesWithoutTabs}</span>
                {reasons.length > 0 && (
                  <span className="grp-tabs__reasons">
                    {reasons.map(([code, count]) => `${tabReasonText(code)} ${count}`).join(', ')}
                  </span>
                )}
              </p>
            )}

            {mismatchIds.length > 0 && (
              <div className="grp-mismatch">
                <span>색인 어긋남 {mismatchIds.length}개</span>
                <button type="button" className="grp-button" onClick={() => onSyncIndex?.(mismatchIds)} disabled={syncing || busy}>
                  {syncing ? '맞추는 중' : '색인 맞추기'}
                </button>
              </div>
            )}

            <div className="grp-years">
              {rows.map((row) => {
                const key = row.academicYear ?? 'none'
                const needsPrimary = row.multi && row.primaryDocumentId == null
                return (
                  <section key={key} className="grp-year" aria-label={row.academicYear ? `${row.academicYear}학년도` : '학년도 빔'}>
                    <h3>
                      {row.academicYear ? `${row.academicYear}학년도` : '학년도 빔'}
                      {needsPrimary && <span className="grp-year__alert">문서 {row.documents.length}개, 대표를 골라 주세요</span>}
                    </h3>
                    <ul>
                      {row.documents.map((document) => (
                        <DocumentLine
                          key={document.documentId}
                          document={document}
                          checked={selectedIds.includes(document.documentId)}
                          onToggle={onToggleDocument}
                          primaryName={row.multi ? `primary-${key}` : null}
                          isPrimary={row.primaryDocumentId === document.documentId}
                          onPrimary={(documentId) => onPrimaryChange?.(row.academicYear, documentId)}
                          disabled={busy}
                        />
                      ))}
                    </ul>
                    {row.multi && row.primaryDocumentId != null && (
                      <button
                        type="button"
                        className="grp-link"
                        onClick={() => onPrimaryChange?.(row.academicYear, null)}
                        disabled={busy}
                      >
                        대표 풀기
                      </button>
                    )}
                  </section>
                )
              })}
            </div>
          </div>

          <div className="grp-actions" data-guide="grpm-5" role="toolbar" aria-label="묶음 작업">
            <span className="grp-actions__count">{selectedCount > 0 ? `${selectedCount}개 고름` : '문서를 고르세요'}</span>
            <div className="grp-actions__buttons">
              <button type="button" className="grp-button" onClick={() => onAction?.('MOVE')} disabled={busy || selectedCount === 0}>옮기기</button>
              <button type="button" className="grp-button" onClick={() => onAction?.('SPLIT')} disabled={busy || selectedCount === 0}>나누기</button>
              <button type="button" className="grp-button" onClick={() => onAction?.('YEAR')} disabled={busy || selectedCount !== 1}>학년도 고치기</button>
              <button type="button" className="grp-button" onClick={() => onAction?.('MERGE')} disabled={busy}>합치기</button>
              <button type="button" className="grp-button" onClick={() => onAction?.('RENAME')} disabled={busy}>이름 고치기</button>
            </div>
          </div>

          <div className="grp-changes" data-guide="grpm-6">
            <h3>최근 반영</h3>
            <StateBlock
              status={changesStatus}
              errorText="반영 기록을 불러오지 못했어요."
              loadingText="기록을 불러오는 중이에요."
              emptyText="아직 반영한 적이 없어요."
              isEmpty={changes.length === 0}
            />
            {changesStatus === 'done' && changes.length > 0 && (
              <ul>
                {changes.map((change) => {
                  const reason = revertBlockReason(change)
                  const confirming = revert?.changeId === change.id
                  return (
                    <li key={change.id} className="grp-change">
                      <span className="grp-change__kind">{changeKindLabel(change.kind)}</span>
                      <span className="grp-change__meta">
                        <span>{timeLabel(change.createdAt)}</span>
                        <span className={change.status === 'FAILED' || change.status === 'MISMATCH' ? 'grp-change__bad' : undefined}>
                          {changeStatusLabel(change.status)}
                        </span>
                      </span>
                      {confirming ? (
                        <span className="grp-change__confirm">
                          {revert.error && <span className="grp-change__bad" role="alert">{revert.error}</span>}
                          <button type="button" className="grp-button" onClick={onCancelRevert} disabled={revert.running}>취소</button>
                          <button
                            type="button"
                            className="grp-button grp-button--primary"
                            onClick={() => onConfirmRevert?.(change)}
                            disabled={revert.running}
                          >
                            {revert.running ? '되돌리는 중' : '직전으로 되돌리기'}
                          </button>
                        </span>
                      ) : reason ? (
                        <span className="grp-change__reason">{reason}</span>
                      ) : (
                        <button type="button" className="grp-button" onClick={() => onRevert?.(change)} disabled={busy}>
                          되돌리기
                        </button>
                      )}
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        </>
      )}
    </div>
  )
}

// 목록과 상세를 함께 놓는 배치. 넓은 화면은 두 단, 좁은 화면은 묶음을 열면 상세만 보인다.
export function GroupsView({ list, detail }) {
  return (
    <div className={detail ? 'grp-layout grp-layout--open' : 'grp-layout'}>
      <GroupListView {...list} />
      {detail && <GroupDetailView {...detail} />}
    </div>
  )
}
