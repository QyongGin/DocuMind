// 문서 관리 화면(관리자 문서 등록 기능 명세 9-2절). 상태는 AdminDashboardPage가 들고 이 컴포넌트는 그리기만 한다.
// 안내 섹션이 같은 컴포넌트를 가나대학 예시 데이터로 그려 data-guide 자리에 테두리를 얹는다.
import {
  academicYearLabel,
  countPendingDocuments,
  DOCUMENT_FILTERS,
  documentStatusText,
  filterDocuments,
  groupLabel,
  hasIndexMismatch,
  oldestPendingDocument,
} from './documentStatus.js'
import { formatDate } from './uploadFiles.js'
import { UploadPanel } from './UploadPanel.jsx'
import './admin-documents.css'

const noop = () => {}

// 상태 글자 색: 검토 대기와 추천은 파랑, 실패는 빨강, 나머지는 회색
function statusTone(document, statusText) {
  if (statusText === '처리 실패' || statusText === '추천 실패') return 'danger'
  if (document.reviewStatus === 'PENDING' || statusText === '추천 만드는 중') return 'action'
  return 'muted'
}

function DocumentRow({ document, statusText, canReview, isBusy, isSyncing, onOpenReview, onOpenChunks, onDelete, onSyncIndex, guideMismatch }) {
  const isProcessing = document.processingStatus === 'PROCESSING'
  const isReady = document.processingStatus === 'READY' || document.processingStatus == null
  const mismatch = hasIndexMismatch(document)
  const hasGroup = Boolean(document.groupKey?.trim())

  return (
    <li className="doc-row">
      <div className="doc-row__main">
        <strong className="doc-row__name">{document.originalName}</strong>
        <div className="doc-row__meta">
          {statusText && (
            <span className={`doc-row__status doc-row__status--${statusTone(document, statusText)}`}>{statusText}</span>
          )}
          <span className={hasGroup ? 'doc-row__group' : 'doc-row__group doc-row__group--empty'}>{groupLabel(document)}</span>
          <span>{academicYearLabel(document)}</span>
          <time dateTime={document.createdAt}>{formatDate(document.createdAt)}</time>
        </div>
        {document.processingStatus === 'FAILED' && document.processingError && (
          <p className="doc-row__error">{document.processingError}</p>
        )}
        {mismatch && (
          <div className="doc-row__mismatch" data-guide={guideMismatch ? 'doc-5' : undefined}>
            <span>색인 어긋남</span>
            <button
              type="button"
              className="doc-button doc-button--line"
              onClick={() => onSyncIndex(document)}
              disabled={isBusy || isSyncing}
            >
              {isSyncing ? '맞추는 중' : '색인 맞추기'}
            </button>
          </div>
        )}
      </div>
      <div className="doc-row__actions">
        <button
          type="button"
          className="doc-button doc-button--primary"
          onClick={() => onOpenReview(document)}
          disabled={!canReview || !isReady}
        >
          검토
        </button>
        <div className="doc-row__wide-actions">
          <button type="button" className="doc-button" onClick={() => onOpenChunks(document)} disabled={!isReady}>
            청크 보기
          </button>
          <button
            type="button"
            className="doc-button doc-button--danger"
            onClick={() => onDelete(document)}
            disabled={isBusy || isProcessing}
          >
            삭제
          </button>
        </div>
        <details className="doc-row__more">
          <summary className="doc-button">더 보기</summary>
          <div className="doc-row__more-menu">
            <button type="button" className="doc-button" onClick={() => onOpenChunks(document)} disabled={!isReady}>
              청크 보기
            </button>
            <button
              type="button"
              className="doc-button doc-button--danger"
              onClick={() => onDelete(document)}
              disabled={isBusy || isProcessing}
            >
              삭제
            </button>
          </div>
        </details>
      </div>
    </li>
  )
}

export function DocumentsView({
  documents = [],
  categories = [],
  isLoading = false,
  loadError = '',
  onRetry = noop,
  filter = 'all',
  onFilterChange = noop,
  query = '',
  onQueryChange = noop,
  category = '전체',
  onCategoryChange = noop,
  candidateStates = {},
  canReview = false,
  onOpenReview = noop,
  onOpenChunks = noop,
  onDelete = noop,
  onSyncIndex = noop,
  syncingIds = [],
  isBusy = false,
  upload = {},
  categoryForm = null,
}) {
  const pendingCount = countPendingDocuments(documents)
  const oldestPending = oldestPendingDocument(documents)
  const visibleDocuments = filterDocuments(documents, { filter, query, category })
  const firstMismatchId = visibleDocuments.find(hasIndexMismatch)?.id
  const categoryNames = ['전체', ...categories.map((item) => item.name), '미분류']

  return (
    <section className="admin-view admin-documents" aria-labelledby="admin-documents-title">
      <div className="admin-section__header">
        <div>
          <p>Documents</p>
          <h1 id="admin-documents-title">문서 관리</h1>
        </div>
      </div>

      {pendingCount > 0 && (
        <div className="doc-todo" data-guide="doc-1">
          <strong>검토 대기 {pendingCount}건</strong>
          <button
            type="button"
            className="doc-button doc-button--primary"
            onClick={() => oldestPending && onOpenReview(oldestPending)}
            disabled={!canReview}
          >
            검토하기
          </button>
        </div>
      )}

      <div className="document-grid">
        <UploadPanel categories={categories} {...upload} />
        {categoryForm && (
          <form className="category-panel" onSubmit={categoryForm.onSubmit}>
            <label>
              카테고리 추가
              <input
                value={categoryForm.name}
                onChange={(event) => categoryForm.onNameChange(event.target.value)}
                placeholder="예: 입학"
              />
            </label>
            <button type="submit" className="admin-ghost-button" disabled={!categoryForm.name.trim()}>
              추가
            </button>
          </form>
        )}
      </div>

      <div className="doc-filters" data-guide="doc-3">
        <div className="doc-filters__chips" role="group" aria-label="검토 상태 거르기">
          {DOCUMENT_FILTERS.map((item) => (
            <button
              key={item.id}
              type="button"
              className={filter === item.id ? 'doc-chip doc-chip--active' : 'doc-chip'}
              aria-pressed={filter === item.id}
              onClick={() => onFilterChange(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>
        <div className="doc-filters__inputs">
          <input
            type="search"
            className="doc-input"
            value={query}
            onChange={(event) => onQueryChange(event.target.value)}
            placeholder="이름 찾기"
            aria-label="문서 이름 찾기"
          />
          <select
            className="doc-input"
            value={category}
            onChange={(event) => onCategoryChange(event.target.value)}
            aria-label="카테고리"
          >
            {categoryNames.map((name) => (
              <option key={name} value={name}>
                {name === '전체' ? '모든 카테고리' : name}
              </option>
            ))}
          </select>
        </div>
      </div>

      <div className="doc-list" aria-label="문서 목록" data-guide="doc-4">
        {isLoading ? (
          <p className="doc-state">문서를 불러오는 중이에요.</p>
        ) : loadError ? (
          <div className="doc-state doc-state--error">
            <p>{loadError}</p>
            <button type="button" className="doc-button" onClick={onRetry}>
              다시 시도
            </button>
          </div>
        ) : documents.length === 0 ? (
          <p className="doc-state">아직 올린 문서가 없어요.</p>
        ) : visibleDocuments.length === 0 ? (
          <p className="doc-state">맞는 문서가 없어요.</p>
        ) : (
          <ul>
            {visibleDocuments.map((document) => (
              <DocumentRow
                key={document.id}
                document={document}
                statusText={documentStatusText(document, {
                  candidatesRunning: candidateStates[document.id] === 'running',
                  candidatesFailed: candidateStates[document.id] === 'failed',
                })}
                canReview={canReview}
                isBusy={isBusy}
                isSyncing={syncingIds.includes(document.id)}
                onOpenReview={onOpenReview}
                onOpenChunks={onOpenChunks}
                onDelete={onDelete}
                onSyncIndex={onSyncIndex}
                guideMismatch={document.id === firstMismatchId}
              />
            ))}
          </ul>
        )}
      </div>
    </section>
  )
}
