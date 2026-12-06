// 「표 주석」 탭(명세 9-3-2절). 그리기만 한다: 바뀐 주석 초안을 onNotesChange로 올린다.
// 원본이 서버에 없는 문서는 지금 대장을 칠해 보여 주기만 하고 「원본 올리기」를 둔다(명세 2-3절).
import { useState } from 'react'
import { clearTable, tableSelection, toggleChecked } from './noteRanges.js'
import { NoteTable } from './NoteTable.jsx'

const noop = () => {}

const hasCandidate = (table) => [...(table.linesBefore ?? []), ...(table.linesAfter ?? [])].some((line) => line.candidate)

function InheritPanel({ inherit, options, onPick, onConfirm, onCancel }) {
  if (inherit.status === 'confirm') {
    return (
      <div className="rev-alert" role="alertdialog" aria-label="지난 판 대장 받기 확인">
        <span>
          {inherit.changes > 0 ? `표 ${inherit.changes}개의 선택이 바뀌어요.` : '바뀌는 표가 없어요.'}
          {inherit.unmatched > 0 ? ` 짝을 못 찾은 표 ${inherit.unmatched}개는 그대로예요.` : ''}
        </span>
        <div className="rev-actions">
          <button type="button" className="rev-button" onClick={onCancel}>취소</button>
          <button type="button" className="rev-button rev-button--primary" disabled={inherit.changes === 0} onClick={onConfirm}>
            덮어쓰기
          </button>
        </div>
      </div>
    )
  }
  return (
    <div className="rev-inherit">
      {options.length === 0
        ? <p className="rev-muted">같은 묶음에 고를 문서가 없어요.</p>
        : (
          <ul className="rev-results">
            {options.map((option) => (
              <li key={option.documentId}>
                <span className="rev-results__name">
                  {option.title}
                  {option.academicYear ? <span className="rev-muted"> {option.academicYear}학년도</span> : null}
                </span>
                <button
                  type="button"
                  className="rev-button"
                  disabled={inherit.status === 'loading'}
                  onClick={() => onPick(option.documentId)}
                >
                  받기
                </button>
              </li>
            ))}
          </ul>
        )}
      {inherit.status === 'loading' && <p className="rev-muted">받는 중이에요.</p>}
      {inherit.status === 'error' && <p className="rev-error">{inherit.error}</p>}
      <button type="button" className="rev-link" onClick={onCancel}>닫기</button>
    </div>
  )
}

export function NotesTab({
  tables = [],
  tablesError = null,
  notes = null,
  editable = true,
  inheritOptions = [],
  inherit = { status: 'idle' },
  upload = { status: 'idle', error: '' },
  onNotesChange = noop,
  onInheritOpen = noop,
  onInheritPick = noop,
  onInheritConfirm = noop,
  onInheritCancel = noop,
  onUploadOriginal = noop,
}) {
  const [onlyCandidates, setOnlyCandidates] = useState(false)
  const checkedTables = notes?.checkedTables ?? []
  const shown = onlyCandidates ? tables.filter(hasCandidate) : tables
  const setTable = (tableNumber, selection) => {
    onNotesChange({ ...notes, tables: { ...(notes?.tables ?? {}), [String(tableNumber)]: selection } })
  }

  if (tables.length === 0) {
    return (
      <div className="rev-tab">
        <p className={tablesError ? 'rev-error' : 'rev-muted'}>{tablesError || '표가 없는 문서예요.'}</p>
      </div>
    )
  }

  return (
    <div className="rev-tab">
      {!editable && (
        <div className="rev-alert" role="alert">
          <span>{upload.status === 'error' ? upload.error : '원본이 서버에 없어 주석을 고칠 수 없어요.'}</span>
          <label className={upload.status === 'loading' ? 'rev-button rev-button--disabled' : 'rev-button'}>
            {upload.status === 'loading' ? '올리는 중' : '원본 올리기'}
            <input
              type="file"
              className="rev-file"
              disabled={upload.status === 'loading'}
              onChange={(event) => {
                const file = event.target.files?.[0]
                event.target.value = ''
                if (file) onUploadOriginal(file)
              }}
            />
          </label>
        </div>
      )}

      <div className="rev-block rev-note-top" data-guide="note-1">
        <p className="rev-strong">표 {tables.length}개 중 {checkedTables.length}개 확인함</p>
        <div className="rev-actions">
          {editable && (
            <button type="button" className="rev-button" onClick={onInheritOpen} disabled={inherit.status !== 'idle'}>
              지난 판 대장 받기
            </button>
          )}
          <button
            type="button"
            className={onlyCandidates ? 'rev-chip rev-chip--on' : 'rev-chip'}
            aria-pressed={onlyCandidates}
            onClick={() => setOnlyCandidates((current) => !current)}
          >
            추천 있는 표만
          </button>
        </div>
        {editable && inherit.status !== 'idle' && (
          <InheritPanel
            inherit={inherit}
            options={inheritOptions}
            onPick={onInheritPick}
            onConfirm={onInheritConfirm}
            onCancel={onInheritCancel}
          />
        )}
      </div>

      {shown.length === 0 && <p className="rev-muted">추천 있는 표가 없어요.</p>}
      {shown.map((table, index) => (
        <NoteTable
          key={table.tableNumber}
          table={table}
          guide={index === 0}
          selection={editable ? tableSelection(notes, table) : tableSelection(null, table)}
          checked={checkedTables.includes(table.tableNumber)}
          editable={editable}
          onChange={(selection) => setTable(table.tableNumber, selection)}
          onClear={() => setTable(table.tableNumber, clearTable())}
          onToggleChecked={() => onNotesChange(toggleChecked(notes, table.tableNumber))}
        />
      ))}
    </div>
  )
}
