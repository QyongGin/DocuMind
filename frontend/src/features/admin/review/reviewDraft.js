// 검토 화면의 초안 계산(관리자 문서 등록 기능 명세 6-2절 5, 6번, 9-3절). 모두 순수 함수라 node --test로 시험한다.
// 화면의 초안 모양: { groupKey, memberIds, academicYear, yearPrimary, searchable, notes }
// notes는 표 주석 편집기가 고치고 이 파일은 그대로 넘긴다.

// GET 응답으로 처음 초안을 만든다. 열린 검토가 없으면 지금 DB 값으로 채운다(명세 2-3절)
export function draftFromReview(data) {
  const draft = data?.review?.draft
  if (draft) {
    return {
      groupKey: draft.groupKey ?? null,
      memberIds: Array.isArray(draft.memberIds) ? [...draft.memberIds] : [],
      academicYear: draft.academicYear ?? null,
      yearPrimary: Boolean(draft.yearPrimary),
      searchable: draft.searchable !== false,
      notes: draft.notes ?? null,
    }
  }
  const current = data?.current ?? {}
  return {
    groupKey: current.groupKey ?? null,
    memberIds: [],
    academicYear: current.academicYear ?? null,
    yearPrimary: Boolean(current.yearPrimary),
    searchable: current.searchExcluded !== true,
    notes: null,
  }
}

// 후보 묶음을 고르면 그 묶음의 지금 구성원을 체크한다. 다른 묶음의 후보 문서는 관리자가 넣는다
export function selectCandidateGroup(draft, group) {
  const memberIds = (group?.members ?? [])
    .filter((member) => member.groupKey === group.groupKey)
    .map((member) => member.documentId)
  return { ...draft, groupKey: group.groupKey, memberIds, yearPrimary: false }
}

export function setNewGroup(draft, name) {
  return { ...draft, groupKey: name, memberIds: [], yearPrimary: false }
}

export function setNoGroup(draft) {
  return { ...draft, groupKey: null, memberIds: [], yearPrimary: false }
}

export function toggleMember(draft, documentId) {
  const memberIds = draft.memberIds.includes(documentId)
    ? draft.memberIds.filter((id) => id !== documentId)
    : [...draft.memberIds, documentId]
  return { ...draft, memberIds }
}

// 입력 칸 글자를 학년도로. 빈 글자는 학년도 없음, 숫자가 아닌 글자는 받지 않는다(초안 그대로)
export function setAcademicYear(draft, text) {
  const value = String(text ?? '').trim()
  if (value === '') {
    return { ...draft, academicYear: null, yearPrimary: false }
  }
  if (!/^\d{1,4}$/.test(value)) {
    return draft
  }
  const academicYear = Number(value)
  if (academicYear === draft.academicYear) {
    return draft
  }
  return { ...draft, academicYear, yearPrimary: false }
}

// 학년도 후보 칩: 같은 해는 한 칩으로 모으고 근거 종류를 모두 적는다. 근거 줄은 처음 나온 것
export function yearCandidates(candidates) {
  const chips = []
  for (const item of candidates?.year ?? []) {
    const found = chips.find((chip) => chip.year === item.year)
    if (found) {
      if (!found.sources.includes(item.source)) found.sources.push(item.source)
    } else {
      chips.push({ year: item.year, sources: [item.source], evidence: item.evidence ?? '' })
    }
  }
  return chips
}

// 「같이 묶을 문서」 행: 고른 후보 묶음의 문서 + 초안에 있지만 후보에 없는 문서(찾아 넣은 것)
// known: 찾아 넣을 때 알게 된 문서 정보 { [documentId]: { title, academicYear, postedAt } }
export function memberRows(candidateGroups, draft, known = {}) {
  const group = (candidateGroups ?? []).find((item) => item.groupKey === draft.groupKey)
  const rows = (group?.members ?? []).map((member) => ({
    ...member,
    signals: member.signals ?? null,
    checked: draft.memberIds.includes(member.documentId),
  }))
  for (const documentId of draft.memberIds) {
    if (rows.some((row) => row.documentId === documentId)) continue
    const info = known[documentId]
    rows.push({
      documentId,
      title: info?.title ?? `문서 ${documentId}`,
      academicYear: info?.academicYear ?? null,
      postedAt: info?.postedAt ?? null,
      signals: null,
      checked: true,
    })
  }
  return rows
}

// 대표 문서 고르기가 필요한지: 체크한 구성원 가운데 이 문서와 학년도가 같은 것
export function sameYearMembers(draft, rows) {
  if (!draft.groupKey?.trim() || draft.academicYear == null) return []
  return rows.filter((row) => row.checked && row.academicYear === draft.academicYear)
}

// PUT 본문(명세 6-2절 6번). documentId는 이 문서 번호(구성원에서 뺀다)
export function buildDraftBody(documentId, draft, draftVersion, decision) {
  const groupKey = draft.groupKey?.trim() || null
  const memberIds = groupKey
    ? [...new Set(draft.memberIds)].filter((id) => id !== documentId)
    : []
  return {
    draftVersion,
    decision,
    groupKey,
    memberIds,
    academicYear: draft.academicYear ?? null,
    yearPrimary: Boolean(groupKey && draft.academicYear != null && draft.yearPrimary),
    searchable: draft.searchable !== false,
    notes: notesBody(draft.notes),
  }
}

// 초안 주석은 서버 칸(afterReviewed, beforeReviewed, tables)만 보낸다. checkedTables(확인함 표)는 화면에만 있다
function notesBody(notes) {
  if (!notes) return null
  return { afterReviewed: Boolean(notes.afterReviewed), beforeReviewed: Boolean(notes.beforeReviewed), tables: notes.tables ?? {} }
}

// 오류 코드(명세 6-0절). code가 없는 응답(검증 실패, 옛 backend)은 HTTP 상태로 가른다
export function errorCode(error) {
  return error?.code ?? error?.data?.code ?? null
}

export function isStaleDraftError(error) {
  if (!error || error.status !== 409) return false
  const code = errorCode(error)
  return code == null || code === 'REVIEW_DRAFT_STALE'
}

// 초안 저장 실패를 저장 줄 상태로. 판 어긋남은 stale(새로 불러오기), 원본 없는 문서의 주석 바꾸기는
// 다시 저장해도 안 되므로 blocked(새로 불러오기), 나머지는 error(다시 저장)
export function saveErrorState(error) {
  if (isStaleDraftError(error)) return { status: 'stale', error: error?.message ?? '' }
  if (errorCode(error) === 'ORIGINAL_FILE_MISSING') {
    return { status: 'blocked', error: '원본 파일이 없어 표 주석을 바꿀 수 없어요. 새로 불러와 주세요.' }
  }
  return { status: 'error', error: error?.message ?? '' }
}
