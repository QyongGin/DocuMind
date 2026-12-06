// 검토 화면(명세 9-3절). 그리기만 한다: 데이터와 상태는 ReviewSection이 들고 내려준다.
// 안내 섹션이 같은 컴포넌트를 가나대학 예시 데이터로 그려 data-guide 자리에 테두리를 얹는다.
import { canRejectReview, reviewStatusLabel } from '../documents/documentStatus.js'
import { ChecksTab } from './ChecksTab.jsx'
import { GroupYearTab } from './GroupYearTab.jsx'
import { appliedText } from '../groups/groupView.js'
import './admin-review.css'

const noop = () => {}

const REVIEW_TABS = [
  { id: 'group', label: '묶음과 학년도' },
  { id: 'notes', label: '표 주석' },
  { id: 'checks', label: '검사' },
]

const PROCESSING_LABELS = { READY: '처리 끝남', PROCESSING: '처리 중', FAILED: '처리 실패' }

const SAVE_LABELS = { saved: '저장됨', pending: '저장 전', saving: '저장 중' }

function subtitle(document) {
  const parts = [
    reviewStatusLabel(document?.reviewStatus) || '검토 전',
    PROCESSING_LABELS[document?.processingStatus],
    document?.searchExcluded ? '검색 제외' : null,
  ]
  return parts.filter(Boolean).join(', ')
}

function SaveLine({ save, onRetrySave, onReload }) {
  if (save.status === 'stale') {
    return (
      <div className="rev-alert" role="alert">
        <span>다른 사람이 먼저 고쳤어요.</span>
        <button type="button" className="rev-button" onClick={onReload}>새로 불러오기</button>
      </div>
    )
  }
  if (save.status === 'blocked') {
    return (
      <div className="rev-alert" role="alert">
        <span>{save.error}</span>
        <button type="button" className="rev-button" onClick={onReload}>새로 불러오기</button>
      </div>
    )
  }
  if (save.status === 'error') {
    return (
      <div className="rev-alert" role="alert">
        <span>{save.error || '저장하지 못했어요.'}</span>
        <button type="button" className="rev-button" onClick={onRetrySave}>다시 저장</button>
      </div>
    )
  }
  return <p className="rev-muted rev-save" aria-live="polite">{SAVE_LABELS[save.status] ?? ''}</p>
}

function CandidatesLine({ review, onCreateCandidates }) {
  const status = review?.candidatesStatus ?? 'NONE'
  if (status === 'RUNNING') return <p className="rev-notice" aria-live="polite">추천 만드는 중</p>
  if (status === 'FAILED') {
    return (
      <div className="rev-alert" role="alert">
        <span>{review?.candidatesError || '추천을 만들지 못했어요.'}</span>
        <button type="button" className="rev-button" onClick={onCreateCandidates}>다시 만들기</button>
      </div>
    )
  }
  if (status === 'NONE') {
    return (
      <div className="rev-notice">
        <span>추천이 아직 없어요.</span>
        <button type="button" className="rev-button" onClick={onCreateCandidates}>추천 만들기</button>
      </div>
    )
  }
  return null
}

function ApplyLine({ apply, onRevert, onShowChecks, onRetryApply, onSyncIndex }) {
  switch (apply.status) {
    case 'saving':
    case 'applying':
      return <p className="rev-notice" aria-live="polite">반영하는 중이에요.</p>
    case 'reverting':
      return <p className="rev-notice" aria-live="polite">되돌리는 중이에요.</p>
    case 'applied': {
      return (
        <div className="rev-notice" aria-live="polite">
          <span>{appliedText(apply.change)}</span>
          <div className="rev-actions">
            {apply.change?.revertible && <button type="button" className="rev-button" onClick={onRevert}>되돌리기</button>}
            <button type="button" className="rev-button" onClick={onShowChecks}>검사 보기</button>
          </div>
        </div>
      )
    }
    case 'reverted':
      return <p className="rev-notice" aria-live="polite">되돌렸어요.</p>
    case 'mismatch':
      return (
        <div className="rev-alert" role="alert">
          <span>색인이 DB와 어긋났어요.</span>
          <button type="button" className="rev-button rev-button--danger" onClick={onSyncIndex}>색인 맞추기</button>
        </div>
      )
    case 'failed':
      return (
        <div className="rev-alert" role="alert">
          <span>{apply.error || '반영하지 못했어요.'}</span>
          <button type="button" className="rev-button" onClick={onRetryApply}>다시 시도</button>
        </div>
      )
    default:
      return null
  }
}

export function ReviewView({
  data,
  draft,
  tab = 'group',
  save = { status: 'saved', error: '' },
  apply = { status: 'idle' },
  rejectAsk = false,
  groupTab = {},
  checksTab = {},
  notesTab = null,
  onTabChange = noop,
  onApply = noop,
  onPreview = noop,
  onReject = noop,
  onRejectConfirm = noop,
  onRejectCancel = noop,
  onReload = noop,
  onRetrySave = noop,
  onCreateCandidates = noop,
  onRevert = noop,
  onRetryApply = noop,
  onSyncIndex = noop,
}) {
  const document = data?.document ?? {}
  const busy = ['saving', 'applying', 'reverting'].includes(apply.status)
  const locked = busy || save.status === 'stale'
  const canReject = canRejectReview(document)
  // 표 주석 탭은 그 내용(NotesTab)을 받은 때만 보인다
  const tabs = notesTab ? REVIEW_TABS : REVIEW_TABS.filter((item) => item.id !== 'notes')

  return (
    <div className="rev">
      <header className="rev-head" data-guide="rev-1">
        <div className="rev-head__title">
          <h1 id="admin-review-title">{document.originalName ?? '문서'}</h1>
          <p className="rev-muted">{subtitle(document)}</p>
        </div>
        <div className="rev-head__side">
          <div className="rev-actions">
            <button type="button" className="rev-button" disabled={locked} onClick={onPreview}>미리 보기</button>
            {canReject && (
              <button type="button" className="rev-button" disabled={locked} onClick={onReject}>승인 안 함</button>
            )}
            <button type="button" className="rev-button rev-button--primary" disabled={locked} onClick={onApply}>반영</button>
          </div>
          <SaveLine save={save} onRetrySave={onRetrySave} onReload={onReload} />
        </div>
      </header>

      {rejectAsk && (
        <div className="rev-alert" role="alertdialog" aria-label="승인 안 함 확인">
          <span>승인하지 않을까요? 검색 제외로 남아요.</span>
          <div className="rev-actions">
            <button type="button" className="rev-button" onClick={onRejectCancel}>취소</button>
            <button type="button" className="rev-button rev-button--danger" onClick={onRejectConfirm}>승인 안 함</button>
          </div>
        </div>
      )}

      <ApplyLine apply={apply} onRevert={onRevert} onShowChecks={() => onTabChange('checks')} onRetryApply={onRetryApply} onSyncIndex={onSyncIndex} />
      <CandidatesLine review={data?.review} onCreateCandidates={onCreateCandidates} />

      <div className="rev-tabs" role="tablist" aria-label="검토 항목" data-guide="rev-2">
        {tabs.map((item) => (
          <button
            key={item.id}
            type="button"
            role="tab"
            id={`rev-tab-${item.id}`}
            aria-selected={item.id === tab}
            aria-controls="rev-tabpanel"
            className={item.id === tab ? 'rev-tabs__tab rev-tabs__tab--on' : 'rev-tabs__tab'}
            onClick={() => onTabChange(item.id)}
          >
            {item.label}
          </button>
        ))}
      </div>

      <div id="rev-tabpanel" role="tabpanel" aria-labelledby={`rev-tab-${tab}`}>
        {tab === 'group' && <GroupYearTab data={data} draft={draft} disabled={locked} {...groupTab} />}
        {tab === 'notes' && notesTab}
        {tab === 'checks' && <ChecksTab groupKey={draft?.groupKey?.trim() || data?.current?.groupKey || null} {...checksTab} />}
      </div>
    </div>
  )
}
