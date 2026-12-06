// 반영 전 미리 보기 시트(관리자 문서 등록 기능 명세 9-3-4절). 검토 화면과 묶음 관리 화면이 함께 쓴다.
// 데이터를 읽지 않고 받은 값만 그린다. 미리 보기 응답 모양은 명세 6-7절.
// 넓은 화면은 오른쪽 패널, 좁은 화면은 아래에서 올라오는 시트. inline이면 덮지 않고 제자리에 그린다(안내 화면용).
import { useEffect, useRef } from 'react'
import { summarizePreview } from '../groups/groupView.js'
import { tabReasonText } from '../tabReasons.js'
import './admin-preview.css'

// 시트 틀: 뒤 덮개, role=dialog, Escape와 덮개 누르기로 닫힘, 열 때 초점을 시트로, 닫으면 원래 자리로
export function SheetFrame({ titleId, title, onClose, closable = true, inline = false, children, footer }) {
  const sheetRef = useRef(null)

  useEffect(() => {
    if (inline) return undefined
    const previous = document.activeElement
    const sheet = sheetRef.current
    const first = sheet?.querySelector('input, select, textarea')
    ;(first ?? sheet)?.focus()
    return () => {
      if (previous instanceof HTMLElement) previous.focus()
    }
  }, [inline])

  useEffect(() => {
    if (inline || !closable) return undefined
    const handleKeyDown = (event) => {
      if (event.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [inline, closable, onClose])

  const sheet = (
    <section
      ref={sheetRef}
      className={inline ? 'sheet sheet--inline' : 'sheet'}
      role={inline ? undefined : 'dialog'}
      aria-modal={inline ? undefined : 'true'}
      aria-labelledby={titleId}
      tabIndex={-1}
    >
      <h2 id={titleId} className="sheet__title">{title}</h2>
      <div className="sheet__body">{children}</div>
      {footer && <div className="sheet__footer">{footer}</div>}
    </section>
  )

  if (inline) return sheet
  return (
    <div className="sheet-backdrop" role="presentation" onMouseDown={(event) => {
      if (closable && event.target === event.currentTarget) onClose()
    }}>
      {sheet}
    </div>
  )
}

function TableItems({ items, documentNames }) {
  return (
    <ul className="preview-tables">
      {items.map((item) => (
        <li key={`${item.documentId}-${item.tableNumber}`}>
          <strong>{item.title || `표 ${item.tableNumber}`}</strong>
          <span>{documentNames?.[item.documentId] ?? `문서 ${item.documentId}`}</span>
          {item.years?.length > 0 && <span>{item.years.join(', ')}학년도</span>}
          {/* 사라지는 표에는 서버가 까닭(판 찾기 이름)을 붙인다 */}
          {item.reason && <span className="preview-reason">{tabReasonText(item.reason)}</span>}
        </li>
      ))}
    </ul>
  )
}

// status: loading(미리 보기 읽는 중), ready, error(미리 보기 실패), applying(반영 중), failed(반영 실패)
export function PreviewSheet({
  title = '미리 보기',
  status,
  preview,
  documentNames,
  errorText,
  progressText,
  onApply,
  onRetry,
  onClose,
  inline = false,
}) {
  const summary = summarizePreview(preview, documentNames)
  const busy = status === 'loading' || status === 'applying'
  const canApply = status === 'ready' || status === 'failed'
  const showResult = preview != null && (canApply || status === 'applying')

  const footer = (
    <div className="preview-actions" data-guide="prv-4">
      {summary.lostLabel && canApply && <span className="preview-lost">{summary.lostLabel}</span>}
      <button type="button" className="sheet-button" onClick={onClose} disabled={status === 'applying'}>
        닫기
      </button>
      {status === 'error' ? (
        <button type="button" className="sheet-button sheet-button--primary" onClick={onRetry}>
          다시 시도
        </button>
      ) : (
        <button type="button" className="sheet-button sheet-button--primary" onClick={onApply} disabled={!canApply}>
          {status === 'applying' ? '반영하는 중' : status === 'failed' ? '다시 반영하기' : '반영하기'}
        </button>
      )}
    </div>
  )

  return (
    <SheetFrame
      titleId="preview-sheet-title"
      title={title}
      onClose={onClose}
      closable={status !== 'applying'}
      inline={inline}
      footer={footer}
    >
      {status === 'loading' && <p className="sheet-state">해 탭을 세는 중이에요.</p>}
      {status === 'error' && <p className="sheet-state sheet-state--error" role="alert">{errorText}</p>}
      {showResult ? (
        <div className="preview-result" aria-busy={busy}>
          <p className={summary.net < 0 ? 'preview-net preview-net--down' : 'preview-net'} data-guide="prv-1">{summary.netLabel}</p>
          {summary.warnings.length > 0 && (
            <ul className="preview-warnings" data-guide="prv-2">
              {summary.warnings.map((text, index) => <li key={index}>{text}</li>)}
            </ul>
          )}
          <div className="preview-lists" data-guide="prv-3">
          <h3>생기는 표 {summary.gainedCount}</h3>
          {summary.gainedCount > 0 ? <TableItems items={preview.gained} documentNames={documentNames} /> : <p className="preview-none">없어요</p>}
          <h3>사라지는 표 {summary.lostCount}</h3>
          {summary.lostCount > 0 ? <TableItems items={preview.lost} documentNames={documentNames} /> : <p className="preview-none">없어요</p>}
          </div>
        </div>
      ) : null}
      {status === 'applying' && <p className="sheet-state" role="status">{progressText || '반영하는 중이에요.'}</p>}
      {status === 'failed' && <p className="sheet-state sheet-state--error" role="alert">{errorText}</p>}
    </SheetFrame>
  )
}
