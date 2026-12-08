import { useEffect, useId, useRef, useState } from 'react'
import { env } from '../../config/env.js'
import { editionKey } from '../../utils/tableEditions.js'
import { parseTable } from '../../utils/tableLines.js'

// 같은 종류 문서의 다른 해 판을 고르는 버튼(docs/project/챗봇-답변-형식.md §3 '다른 해 판 고르기').
// 판이 하나면 그리지 않는다
function EditionButtons({ editions, selectedKey, loadingKey, onSelect }) {
  if (!editions || editions.length < 2) return null

  return (
    <div className="answer-table__editions" role="group" aria-label="다른 해 표">
      {editions.map((edition) => {
        const key = editionKey(edition)
        const isSelected = key === (loadingKey ?? selectedKey)
        return (
          <button
            key={key}
            type="button"
            className={isSelected ? 'answer-table__edition answer-table__edition--selected' : 'answer-table__edition'}
            aria-pressed={isSelected}
            aria-busy={key === loadingKey}
            onClick={() => onSelect(edition)}
          >
            {edition.academicYear}
          </button>
        )
      })}
    </div>
  )
}

// 답이 가리킨 근거에 든 표의 원본 전체(docs/project/챗봇-답변-형식.md §2 '표를 함께 보일 때').
// 긴 표는 처음 몇 행만 보이고 펼친다. 넓은 표는 표 안에서만 가로로 민다
function AnswerTable({ table, editions, onSelectEdition }) {
  const [isExpanded, setIsExpanded] = useState(false)
  const [loadingKey, setLoadingKey] = useState(null)
  const [error, setError] = useState('')
  // 늦게 온 응답이 나중에 고른 판을 되돌리지 않게 마지막에 고른 판만 반영한다
  const lastRequestRef = useRef(0)
  const titleId = useId()
  const bodyId = useId()
  // 표가 화면보다 넓어 오른쪽으로 더 밀 수 있는지. 밀 수 있으면 오른쪽 끝을 흐리게 보인다
  const scrollRef = useRef(null)
  const [canScrollMore, setCanScrollMore] = useState(false)
  const updateCanScrollMore = () => {
    const element = scrollRef.current
    if (!element) return
    setCanScrollMore(element.scrollLeft + element.clientWidth < element.scrollWidth - 1)
  }

  useEffect(() => {
    updateCanScrollMore()
    window.addEventListener('resize', updateCanScrollMore)
    return () => window.removeEventListener('resize', updateCanScrollMore)
  }, [table, isExpanded])
  const { headerRows, bodyRows } = parseTable(table)
  if (headerRows.length + bodyRows.length === 0) return null

  const canCollapse = bodyRows.length > env.tablePreviewRows
  const visibleRows = canCollapse && !isExpanded ? bodyRows.slice(0, env.tablePreviewRows) : bodyRows

  const selectEdition = async (edition) => {
    const request = ++lastRequestRef.current
    setError('')
    if (editionKey(edition) === editionKey(table)) {
      setLoadingKey(null)
      return
    }
    setLoadingKey(editionKey(edition))
    try {
      await onSelectEdition(edition, () => request === lastRequestRef.current)
    } catch {
      if (request === lastRequestRef.current) setError(`${edition.academicYear}학년도 표를 불러오지 못했어요.`)
    } finally {
      if (request === lastRequestRef.current) setLoadingKey(null)
    }
  }

  return (
    <section className="source-card answer-table" aria-labelledby={titleId}>
      <h2 id={titleId}>{table.title}</h2>
      {table.documentTitle && !table.title.includes(table.documentTitle) && (
        <p className="answer-table__document">{table.documentTitle}</p>
      )}
      <EditionButtons
        editions={editions}
        selectedKey={editionKey(table)}
        loadingKey={loadingKey}
        onSelect={selectEdition}
      />
      {loadingKey && (
        <p className="answer-table__status" role="status">
          불러오는 중
        </p>
      )}
      {error && (
        <p className="answer-table__status answer-table__status--error" role="alert">
          {error}
        </p>
      )}
      <div
        id={bodyId}
        ref={scrollRef}
        className={canScrollMore ? 'answer-table__scroll answer-table__scroll--more' : 'answer-table__scroll'}
        role="region"
        aria-labelledby={titleId}
        tabIndex={0}
        onScroll={updateCanScrollMore}
      >
        <table>
          {headerRows.length > 0 && (
            <thead>
              {headerRows.map((row, rowIndex) => (
                <tr key={rowIndex}>
                  {row.map((cell, cellIndex) => (
                    <th key={cellIndex} scope="col">
                      {cell}
                    </th>
                  ))}
                </tr>
              ))}
            </thead>
          )}
          <tbody>
            {visibleRows.map((row, rowIndex) => (
              <tr key={rowIndex}>
                {row.map((cell, cellIndex) => (
                  <td key={cellIndex}>{cell}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {canCollapse && (
        <button
          type="button"
          className="answer-table__toggle"
          aria-expanded={isExpanded}
          aria-controls={bodyId}
          onClick={() => setIsExpanded(!isExpanded)}
        >
          {isExpanded ? '표 접기' : `표 전체 보기 (${bodyRows.length.toLocaleString()}행)`}
        </button>
      )}
      {table.notes?.length > 0 && (
        <ul className="answer-table__notes" aria-label="표 아래 주석">
          {table.notes.map((note, index) => (
            <li key={index}>{note}</li>
          ))}
        </ul>
      )}
    </section>
  )
}

/**
 * 답에 붙은 표들. 판 버튼은 서버가 처음 준 표의 판 목록을 쓴다.
 *
 * @param {{ tables: object[], shownTables: object[], onSelectEdition: Function }} props
 *   shownTables는 지금 보이는 판(tables와 같은 순서), onSelectEdition(자리, 판, 아직 유효한지)은 판을 받아 바꾼다
 */
export function AnswerTables({ tables, shownTables, onSelectEdition }) {
  return tables.map((table, index) => (
    <AnswerTable
      key={index}
      table={shownTables[index] ?? table}
      editions={table.editions}
      onSelectEdition={(edition, isCurrent) => onSelectEdition(index, edition, isCurrent)}
    />
  ))
}
