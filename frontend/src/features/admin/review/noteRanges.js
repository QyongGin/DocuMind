// 표 주석 편집기의 줄 고르기 계산(관리자 문서 등록 기능 명세 9-3-2절). 모두 순수 함수라 node --test로 시험한다.
// 선택은 원문 줄 번호(n, 1부터) 목록이다. 표 뒤 줄은 주석(after), 표 앞 줄은 범례(before).
// 초안 notes 모양: { afterReviewed, beforeReviewed, tables: { "<표 번호>": { after: [n], before: [n] } }, checkedTables: [표 번호] }

const sortedUnique = (values) => [...new Set(values)].sort((a, b) => a - b)

// 줄 하나를 누르면 넣거나 뺀다
export function toggleLine(selected, n) {
  return selected.includes(n) ? selected.filter((value) => value !== n) : sortedUnique([...selected, n])
}

// 이어진 번호끼리 묶은 범위 [[첫 줄, 끝 줄], ...]
export function rangesOf(selected) {
  const ranges = []
  for (const n of sortedUnique(selected)) {
    const last = ranges[ranges.length - 1]
    if (last && n === last[1] + 1) {
      last[1] = n
    } else {
      ranges.push([n, n])
    }
  }
  return ranges
}

// 범위 하나의 첫 줄(edge 'start')이나 끝 줄(edge 'end') 손잡이를 toN 줄로 옮긴다.
// 넘은 줄은 모두 들어가거나 빠지고, 반대쪽 끝을 넘지 못해 한 줄은 남는다. 다른 범위와 닿으면 한 덩어리가 된다.
// lineNumbers: 그 영역(표 앞이나 표 뒤)에 있는 줄 번호 모두
export function moveHandle(selected, range, edge, toN, lineNumbers) {
  const [start, end] = range
  const first = Math.min(...lineNumbers)
  const last = Math.max(...lineNumbers)
  const target = Math.min(Math.max(toN, first), last)
  const nextStart = edge === 'start' ? Math.min(target, end) : start
  const nextEnd = edge === 'end' ? Math.max(target, start) : end
  const others = selected.filter((n) => n < start || n > end)
  const block = lineNumbers.filter((n) => n >= nextStart && n <= nextEnd)
  return sortedUnique([...others, ...block])
}

// 줄 위를 끌어 고르기: 누른 줄(fromN)에서 지금 줄(toN)까지를 한 번에 넣거나 뺀다.
// 누른 줄이 꺼져 있었으면 넣고, 켜져 있었으면 뺀다. base는 누른 순간의 선택이라 되돌아오면 줄어든다
export function dragLines(base, fromN, toN, lineNumbers) {
  const low = Math.min(fromN, toN)
  const high = Math.max(fromN, toN)
  const block = lineNumbers.filter((n) => n >= low && n <= high)
  if (base.includes(fromN)) {
    return base.filter((n) => !block.includes(n))
  }
  return sortedUnique([...base, ...block])
}

// 「주석 없음」: 그 표의 앞뒤 선택을 모두 푼다
export function clearTable() {
  return { after: [], before: [] }
}

const currentLines = (lines) => (lines ?? []).filter((line) => line.current).map((line) => line.n)

// 표 하나의 지금 선택: 초안에 있으면 초안, 없으면 지금 반영된 대장에 든 줄
export function tableSelection(notes, table) {
  const saved = notes?.tables?.[String(table.tableNumber)]
  if (saved) {
    return { after: saved.after ?? [], before: saved.before ?? [] }
  }
  return { after: currentLines(table.linesAfter), before: currentLines(table.linesBefore) }
}

// 초안에 주석이 없을 때(열린 검토가 없는 기존 문서) 지금 대장으로 채운 초안
export function notesFromTables(tables) {
  const entries = (tables ?? []).map((table) => [String(table.tableNumber), tableSelection(null, table)])
  return { afterReviewed: true, beforeReviewed: true, tables: Object.fromEntries(entries), checkedTables: [] }
}

const sameList = (a = [], b = []) => a.length === b.length && sortedUnique(a).every((n, index) => n === sortedUnique(b)[index])

// 지난 판 대장 받기(6-2절 9번 응답)로 덮어쓸 때 선택이 바뀌는 표 수
export function countInheritChanges(notes, inherit) {
  return (inherit?.tables ?? []).filter((item) => {
    const saved = notes?.tables?.[String(item.tableNumber)]
    return !saved || !sameList(saved.after, item.after) || !sameList(saved.before, item.before)
  }).length
}

// 받은 표만 덮어쓴다. 받지 못한 표는 그대로 둔다
export function applyInherited(notes, inherit) {
  const tables = { ...(notes?.tables ?? {}) }
  for (const item of inherit?.tables ?? []) {
    tables[String(item.tableNumber)] = { after: sortedUnique(item.after ?? []), before: sortedUnique(item.before ?? []) }
  }
  return { ...notes, tables }
}

// 「확인함」 토글. 반영에는 영향이 없고 맨 위 셈에만 쓴다
export function toggleChecked(notes, tableNumber) {
  const checked = notes?.checkedTables ?? []
  return {
    ...notes,
    checkedTables: checked.includes(tableNumber)
      ? checked.filter((value) => value !== tableNumber)
      : sortedUnique([...checked, tableNumber]),
  }
}

// PUT 본문의 notes(6-2절 6번). 표 번호 순으로 적고, 원문에 없는 표와 줄 번호는 뺀다
export function buildNotesDraft(notes, tables) {
  const byNumber = new Map((tables ?? []).map((table) => [String(table.tableNumber), table]))
  // 표 번호는 정수 글자라 객체 열쇠가 늘 작은 번호부터 나온다(JSON도 그 순서)
  const numbers = Object.keys(notes?.tables ?? {}).filter((key) => byNumber.has(key))
  const pick = (values, lines) => {
    const known = new Set((lines ?? []).map((line) => line.n))
    return sortedUnique(values ?? []).filter((n) => known.has(n))
  }
  const draftTables = {}
  for (const key of numbers) {
    const table = byNumber.get(key)
    draftTables[key] = {
      after: pick(notes.tables[key].after, table.linesAfter),
      before: pick(notes.tables[key].before, table.linesBefore),
    }
  }
  return {
    afterReviewed: notes?.afterReviewed !== false,
    beforeReviewed: notes?.beforeReviewed !== false,
    tables: draftTables,
    checkedTables: sortedUnique(notes?.checkedTables ?? []).filter((n) => byNumber.has(String(n))),
  }
}
