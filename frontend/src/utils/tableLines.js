// 표 줄(AI 서버 표 조회, docs/project/챗봇-답변-형식.md §3)을 행과 칸으로 나눈다.
// raw는 양 끝 막대와 구분 줄이 있는 마크다운 표 줄(|가|나|), odl은 '가 | 나' 줄이다
const SEPARATOR_LINE = /^\s*\|(\s*:?-{3,}:?\s*\|)+\s*$/

function cleanCell(cell) {
  return cell
    .replaceAll('\\|', '|')
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/\*\*(.+?)\*\*/g, '$1')
    .trim()
}

function splitRaw(line) {
  // 칸 안의 막대는 \| 로 적혀 있다
  return line.trim().replace(/^\|/, '').replace(/\|$/, '').split(/(?<!\\)\|/)
}

function splitOdl(line) {
  // 줄 앞뒤 공백이 지워지면 첫 칸이나 마지막 칸이 빈 줄의 구분자가 '| '나 ' |'로 남는다
  return ` ${line} `.split(' | ')
}

/**
 * 화면용 답의 표를 머리글 행과 본문 행으로 나눈다. 칸 수가 모자란 행은 빈 칸을 채운다.
 *
 * @param {{ shape: string, header: string[], lines: string[] }} table
 * @returns {{ headerRows: string[][], bodyRows: string[][] }}
 */
export function parseTable(table) {
  const isRaw = table.shape === 'raw'
  const isRow = (line) => line.trim() !== '' && !(isRaw && SEPARATOR_LINE.test(line))
  const rows = (table.lines ?? [])
    .filter(isRow)
    .map((line) => (isRaw ? splitRaw(line) : splitOdl(line)).map(cleanCell))
  const columnCount = Math.max(0, ...rows.map((row) => row.length))
  const filled = rows.map((row) => [...row, ...Array(columnCount - row.length).fill('')])
  const headerCount = (table.header ?? []).filter(isRow).length

  return { headerRows: filled.slice(0, headerCount), bodyRows: filled.slice(headerCount) }
}
