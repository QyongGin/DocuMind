// 표 하나의 주석 편집 덩어리(명세 9-3-2절 note-2). 그리기만 한다: 바뀐 선택을 onChange로 올린다.
// 줄을 누르면 고르고 풀고, 마우스로 줄 위를 끌면 지나간 줄을 한 번에 고르거나 푼다.
// 칠해진 범위의 위아래 손잡이를 끌어(마우스, 터치) 첫 줄과 끝 줄을 옮긴다.
// 손잡이에 초점을 두고 위아래 화살표 키로도 한 줄씩 옮긴다. 글자를 새로 써넣는 입력은 없다.
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { dragLines, moveHandle, rangesOf, toggleLine } from './noteRanges.js'

const noop = () => {}

const SOURCE_LABELS = { INHERITED: '물려받음', RULE: '기호 규칙' }

// 표 머리의 구분 줄(|---|)은 읽기에 쓸모가 없어 뺀다
const isSeparator = (line) => /^\|?\s*:?-{3,}/.test(line.trim())

function lineMeta(line) {
  return [
    line.candidate && SOURCE_LABELS[line.source],
    line.repeats > 0 && `다른 표에도 있음 ${line.repeats}`,
    line.current && '반영됨',
  ].filter(Boolean)
}

function LineList({ kind, lines, selected, editable, onChange }) {
  const listRef = useRef(null)
  const focusHandleRef = useRef(null)
  const onChangeRef = useRef(onChange)
  const lineNumbers = lines.map((line) => line.n)
  const ranges = rangesOf(selected)
  const label = kind === 'after' ? '주석' : '범례'

  // 화살표 키로 옮긴 뒤 초점을 옮겨 간 손잡이에 다시 둔다
  useLayoutEffect(() => {
    onChangeRef.current = onChange
    if (!focusHandleRef.current) return
    listRef.current?.querySelector(`[data-handle="${focusHandleRef.current}"]`)?.focus()
    focusHandleRef.current = null
  })

  const lineAt = (x, y) => {
    const element = document.elementFromPoint(x, y)?.closest('[data-line-n]')
    return element && listRef.current?.contains(element) ? Number(element.dataset.lineN) : null
  }

  // 끄는 동안 손잡이는 다른 줄로 옮겨 그려져 요소가 바뀐다. 그래서 포인터는 window에서 듣는다.
  // 늘 누른 순간의 선택(base)에서 다시 계산하므로 줄을 넘었다 돌아와도 어긋나지 않는다
  const stopDrag = useRef(() => {})
  useEffect(() => () => stopDrag.current(), [])

  // 끌기 하나를 window에 건다. next(n)은 포인터가 n번 줄 위에 있을 때의 선택을 돌려준다
  const trackPointer = (event, next) => {
    const drag = { pointerId: event.pointerId }
    const follow = (moveEvent) => {
      if (moveEvent.pointerId !== drag.pointerId) return
      const n = lineAt(moveEvent.clientX, moveEvent.clientY)
      if (n != null) onChangeRef.current(next(n))
    }
    const finish = (upEvent) => {
      if (upEvent.pointerId !== drag.pointerId) return
      // 놓는 자리도 한 번 더 잰다(마지막 pointermove 없이 놓는 경우)
      if (upEvent.type === 'pointerup') follow(upEvent)
      stopDrag.current()
    }
    stopDrag.current()
    window.addEventListener('pointermove', follow)
    window.addEventListener('pointerup', finish)
    window.addEventListener('pointercancel', finish)
    stopDrag.current = () => {
      window.removeEventListener('pointermove', follow)
      window.removeEventListener('pointerup', finish)
      window.removeEventListener('pointercancel', finish)
      stopDrag.current = () => {}
    }
  }

  const startDrag = (event, range, edge) => {
    if (event.button != null && event.button !== 0) return
    event.preventDefault()
    const base = selected
    trackPointer(event, (n) => moveHandle(base, range, edge, n, lineNumbers))
  }

  // 마우스로 줄을 누른 채 끌면 지나간 줄을 한 번에 고르거나 푼다. 누르고 바로 떼면 그 줄 하나만 바뀐다.
  // 터치는 끌면 화면이 밀려야 하므로 누르기(click)만 받는다
  const draggedByMouse = useRef(false)
  const startLineDrag = (event, n) => {
    if (event.pointerType !== 'mouse' || event.button !== 0) return
    event.preventDefault()
    event.currentTarget.focus()
    draggedByMouse.current = true
    // 다른 줄에서 떼면 click이 오지 않는다. 그때도 표시를 지워 다음 키보드 누르기가 먹게 한다
    window.addEventListener('pointerup', () => setTimeout(() => { draggedByMouse.current = false }, 0), { once: true })
    const base = selected
    onChange(dragLines(base, n, n, lineNumbers))
    trackPointer(event, (toN) => dragLines(base, n, toN, lineNumbers))
  }

  // 마우스 끌기가 이미 바꿨으면 뒤따르는 click은 넘긴다. 키보드와 터치의 click은 한 줄을 바꾼다
  const clickLine = (n) => {
    if (draggedByMouse.current) {
      draggedByMouse.current = false
      return
    }
    onChange(toggleLine(selected, n))
  }

  const stepHandle = (event, range, edge) => {
    if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') return
    event.preventDefault()
    const at = edge === 'start' ? range[0] : range[1]
    const index = lineNumbers.indexOf(at) + (event.key === 'ArrowUp' ? -1 : 1)
    if (index < 0 || index >= lineNumbers.length) return
    const next = moveHandle(selected, range, edge, lineNumbers[index], lineNumbers)
    // 옮긴 손잡이는 반대쪽 끝(그대로 남는 줄)을 품은 범위의 그쪽 끝에 있다
    const anchor = edge === 'start' ? range[1] : range[0]
    const moved = rangesOf(next).find(([s, e]) => s <= anchor && anchor <= e)
    onChange(next)
    if (moved) focusHandleRef.current = `${edge}-${edge === 'start' ? moved[0] : moved[1]}`
  }

  const handle = (range, edge) => (
    <button
      type="button"
      className={`rev-handle rev-handle--${edge}`}
      data-handle={`${edge}-${edge === 'start' ? range[0] : range[1]}`}
      aria-label={`${label} 범위 ${edge === 'start' ? '첫' : '끝'} 줄, 위아래 화살표로 옮겨요`}
      onPointerDown={(event) => startDrag(event, range, edge)}
      onKeyDown={(event) => stepHandle(event, range, edge)}
    />
  )

  return (
    <ul ref={listRef} className="rev-lines" aria-label={`표 ${kind === 'after' ? '뒤' : '앞'} 줄`}>
      {lines.map((line) => {
        const isOn = selected.includes(line.n)
        const startRange = ranges.find(([s]) => s === line.n)
        const endRange = ranges.find(([, e]) => e === line.n)
        const meta = lineMeta(line)
        return (
          <li
            key={line.n}
            data-line-n={line.n}
            className={[
              'rev-line-row',
              isOn && 'rev-line-row--on',
              startRange && 'rev-line-row--first',
              endRange && 'rev-line-row--last',
            ].filter(Boolean).join(' ')}
          >
            <span className="rev-line-row__rail">
              {editable && startRange && handle(startRange, 'start')}
              {editable && endRange && handle(endRange, 'end')}
            </span>
            {editable
              ? (
                <button
                  type="button"
                  className="rev-line-row__text"
                  aria-pressed={isOn}
                  onPointerDown={(event) => startLineDrag(event, line.n)}
                  onClick={() => clickLine(line.n)}
                >
                  {line.text}
                </button>
              )
              : <span className="rev-line-row__text">{line.text}</span>}
            {meta.length > 0 && <span className="rev-line-row__meta">{meta.join(', ')}</span>}
          </li>
        )
      })}
    </ul>
  )
}

export function NoteTable({ table, selection, checked = false, editable = true, guide = false, onChange = noop, onClear = noop, onToggleChecked = noop }) {
  const [showAll, setShowAll] = useState(false)
  const rows = (table.headRows?.length ? table.headRows : table.header ?? []).filter((line) => !isSeparator(line))
  const shownRows = showAll ? rows : rows.slice(0, 2)
  const titleId = `rev-note-table-${table.tableNumber}`

  return (
    <section className="rev-note-table" data-guide={guide ? 'note-2' : undefined} aria-labelledby={titleId}>
      <div className="rev-note-table__head">
        <h3 id={titleId}>
          <span className="rev-muted">표 {table.tableNumber}</span> {table.title}
        </h3>
        <div className="rev-actions">
          {editable && (
            <button type="button" className="rev-button" onClick={onClear}>주석 없음</button>
          )}
          <button
            type="button"
            className={checked ? 'rev-button rev-button--on' : 'rev-button'}
            aria-pressed={checked}
            onClick={onToggleChecked}
          >
            {checked ? '확인함 ✓' : '확인함'}
          </button>
        </div>
      </div>

      {table.linesBefore?.length > 0 && (
        <div className="rev-note-part">
          <p className="rev-note-part__label">표 앞 줄 (범례)</p>
          <LineList
            kind="before"
            lines={table.linesBefore}
            selected={selection.before}
            editable={editable}
            onChange={(before) => onChange({ ...selection, before })}
          />
        </div>
      )}

      <div className="rev-note-part">
        <p className="rev-note-part__label">표</p>
        <div className="rev-note-rows">
          {shownRows.map((line, index) => <p key={index} className="rev-line">{line}</p>)}
        </div>
        {rows.length > 2 && (
          <button type="button" className="rev-link" onClick={() => setShowAll((current) => !current)}>
            {showAll ? '접기' : `앞쪽 행 더 보기 (전체 ${table.rowsTotal ?? rows.length}행)`}
          </button>
        )}
      </div>

      <div className="rev-note-part">
        <p className="rev-note-part__label">표 뒤 줄 (주석)</p>
        {table.linesAfter?.length > 0
          ? (
            <LineList
              kind="after"
              lines={table.linesAfter}
              selected={selection.after}
              editable={editable}
              onChange={(after) => onChange({ ...selection, after })}
            />
          )
          : <p className="rev-muted">표 뒤 줄이 없어요.</p>}
      </div>
    </section>
  )
}
