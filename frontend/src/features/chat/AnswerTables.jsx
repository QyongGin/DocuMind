import { useId, useState } from 'react'
import { env } from '../../config/env.js'
import { parseTable } from '../../utils/tableLines.js'

// 답이 가리킨 근거에 든 표의 원본 전체(docs/project/챗봇-답변-형식.md §2 '표를 함께 보일 때').
// 긴 표는 처음 몇 행만 보이고 펼친다. 넓은 표는 표 안에서만 가로로 민다
function AnswerTable({ table }) {
  const [isExpanded, setIsExpanded] = useState(false)
  const titleId = useId()
  const bodyId = useId()
  const { headerRows, bodyRows } = parseTable(table)
  if (headerRows.length + bodyRows.length === 0) return null

  const canCollapse = bodyRows.length > env.tablePreviewRows
  const visibleRows = canCollapse && !isExpanded ? bodyRows.slice(0, env.tablePreviewRows) : bodyRows

  return (
    <section className="source-card answer-table" aria-labelledby={titleId}>
      <h2 id={titleId}>{table.title}</h2>
      {table.documentTitle && !table.title.includes(table.documentTitle) && (
        <p className="answer-table__document">{table.documentTitle}</p>
      )}
      <div id={bodyId} className="answer-table__scroll" role="region" aria-labelledby={titleId} tabIndex={0}>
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

export function AnswerTables({ tables }) {
  return (tables ?? []).map((table, index) => <AnswerTable key={index} table={table} />)
}
