// 「묶음과 학년도」 탭(명세 9-3-1절). 그리기만 한다: 초안을 받아 바뀐 초안을 onDraftChange로 올린다.
import {
  memberRows,
  sameYearMembers,
  selectCandidateGroup,
  setAcademicYear,
  setNewGroup,
  setNoGroup,
  toggleMember,
  yearCandidates,
} from './reviewDraft.js'

const noop = () => {}

const SIGNALS = [
  ['title', '제목'],
  ['header', '표 머리'],
  ['body', '본문'],
  ['boardFormat', '게시판과 형식'],
]

function groupMode(draft, candidateGroups, currentGroupKey) {
  if (draft.groupKey == null) return 'none'
  if (candidateGroups.some((group) => group.groupKey === draft.groupKey)) return `group:${draft.groupKey}`
  if (currentGroupKey && draft.groupKey === currentGroupKey) return `group:${currentGroupKey}`
  return 'new'
}

function Signals({ signals, className }) {
  if (!signals) return null
  return (
    <ul className={`rev-signals ${className}`} aria-label="비슷한 점">
      {SIGNALS.map(([key, label]) => (
        <li key={key} className={signals[key] ? 'rev-signal rev-signal--on' : 'rev-signal'}>
          {label}
        </li>
      ))}
    </ul>
  )
}

// 좁은 화면에서는 신호 칸도 「근거 보기」 안으로 들어간다(명세 9-3-1절 375px)
function Evidence({ evidence, signals }) {
  const lines = [
    evidence?.title && `제목: ${evidence.title}`,
    evidence?.header?.line && `표 머리: ${evidence.header.line}`,
    evidence?.body?.line && `본문: ${evidence.body.line}`,
  ].filter(Boolean)
  if (lines.length === 0 && !signals) return null
  return (
    <details className={lines.length === 0 ? 'rev-evidence rev-evidence--narrow' : 'rev-evidence'}>
      <summary>근거 보기</summary>
      <Signals signals={signals} className="rev-signals--narrow" />
      {lines.length > 0 && (
        <ul>
          {lines.map((line) => <li key={line}>{line}</li>)}
        </ul>
      )}
    </details>
  )
}

function MemberRow({ row, disabled, onToggle }) {
  const inputId = `rev-member-${row.documentId}`
  return (
    <li className="rev-member">
      <input id={inputId} type="checkbox" checked={row.checked} disabled={disabled} onChange={() => onToggle(row.documentId)} />
      <div className="rev-member__body">
        <label htmlFor={inputId} className="rev-member__title">{row.title}</label>
        <p className="rev-muted">
          {row.academicYear ? `${row.academicYear}학년도` : '학년도 없음'}
          {row.postedAt ? `, ${row.postedAt}` : ''}
        </p>
        <Signals signals={row.signals} className="rev-signals--wide" />
        {row.renamed && <p className="rev-muted">제목이 달라요</p>}
        {row.weak && <p className="rev-muted">다른 문서와 덜 비슷해요</p>}
        <Evidence evidence={row.evidence} signals={row.signals} />
      </div>
    </li>
  )
}

export function GroupYearTab({
  data,
  draft,
  known = {},
  search = { query: '', status: 'idle', results: [] },
  onDraftChange = noop,
  onSearchQueryChange = noop,
  onSearch = noop,
  onAddMember = noop,
  disabled = false,
}) {
  const candidates = data?.review?.candidates ?? null
  const candidateGroups = candidates?.group ?? []
  const currentGroupKey = data?.current?.groupKey ?? null
  const documentId = data?.document?.id
  const mode = groupMode(draft, candidateGroups, currentGroupKey)
  const rows = memberRows(candidateGroups, draft, known)
  const sameYear = sameYearMembers(draft, rows)
  const chips = yearCandidates(candidates)
  const chosenChip = chips.find((chip) => chip.year === draft.academicYear)
  const showCurrent = currentGroupKey && !candidateGroups.some((group) => group.groupKey === currentGroupKey)
  const hasGroup = Boolean(draft.groupKey?.trim())

  return (
    <div className="rev-tab">
      <fieldset className="rev-block" data-guide="grp-1" disabled={disabled}>
        <legend>묶음</legend>
        <div className="rev-options">
          {candidateGroups.map((group) => (
            <label key={group.groupKey} className="rev-option">
              <input
                type="radio"
                name="rev-group"
                checked={mode === `group:${group.groupKey}`}
                onChange={() => onDraftChange(selectCandidateGroup(draft, group))}
              />
              <span className="rev-option__text">
                <strong>{group.groupKey}</strong>
                <span className="rev-muted">
                  문서 {group.documentCount}개{group.years?.length ? `, ${group.years.join(', ')}` : ''}
                </span>
              </span>
            </label>
          ))}
          {showCurrent && (
            <label className="rev-option">
              <input
                type="radio"
                name="rev-group"
                checked={mode === `group:${currentGroupKey}`}
                onChange={() => onDraftChange({ ...draft, groupKey: currentGroupKey, yearPrimary: false })}
              />
              <span className="rev-option__text">
                <strong>{currentGroupKey}</strong>
                <span className="rev-muted">지금 묶음</span>
              </span>
            </label>
          )}
          <label className="rev-option">
            <input
              type="radio"
              name="rev-group"
              checked={mode === 'new'}
              onChange={() => onDraftChange(setNewGroup(draft, ''))}
            />
            <span className="rev-option__text"><strong>새 묶음</strong></span>
          </label>
          {mode === 'new' && (
            <input
              className="rev-input"
              type="text"
              aria-label="새 묶음 이름"
              placeholder="묶음 이름"
              maxLength={200}
              value={draft.groupKey ?? ''}
              onChange={(event) => onDraftChange(setNewGroup(draft, event.target.value))}
            />
          )}
          <label className="rev-option">
            <input
              type="radio"
              name="rev-group"
              checked={mode === 'none'}
              onChange={() => onDraftChange(setNoGroup(draft))}
            />
            <span className="rev-option__text"><strong>묶음 없음</strong></span>
          </label>
        </div>
      </fieldset>

      {hasGroup && (
        <section className="rev-block" data-guide="grp-2" aria-labelledby="rev-members-title">
          <h3 id="rev-members-title">같이 묶을 문서</h3>
          {rows.length === 0
            ? <p className="rev-muted">아직 고른 문서가 없어요.</p>
            : (
              <ul className="rev-members">
                {rows.map((row) => (
                  <MemberRow key={row.documentId} row={row} disabled={disabled} onToggle={(id) => onDraftChange(toggleMember(draft, id))} />
                ))}
              </ul>
            )}
        </section>
      )}

      {hasGroup && (
        <section className="rev-block" data-guide="grp-3" aria-labelledby="rev-search-title">
          <h3 id="rev-search-title">문서 찾아 넣기</h3>
          <form
            className="rev-search"
            onSubmit={(event) => {
              event.preventDefault()
              onSearch(search.query)
            }}
          >
            <input
              className="rev-input"
              type="search"
              aria-label="문서 이름"
              placeholder="문서 이름"
              value={search.query}
              disabled={disabled}
              onChange={(event) => onSearchQueryChange(event.target.value)}
            />
            <button type="submit" className="rev-button" disabled={disabled || !search.query.trim()}>찾기</button>
          </form>
          {search.status === 'loading' && <p className="rev-muted">찾는 중이에요.</p>}
          {search.status === 'error' && <p className="rev-error">{search.error}</p>}
          {search.status === 'done' && search.results.length === 0 && <p className="rev-muted">맞는 문서가 없어요.</p>}
          {search.results.length > 0 && (
            <ul className="rev-results">
              {search.results
                .filter((item) => item.id !== documentId)
                .map((item) => (
                  <li key={item.id}>
                    <span className="rev-results__name">{item.originalName}</span>
                    <button
                      type="button"
                      className="rev-button"
                      disabled={disabled || draft.memberIds.includes(item.id)}
                      onClick={() => onAddMember(item)}
                    >
                      {draft.memberIds.includes(item.id) ? '넣음' : '넣기'}
                    </button>
                  </li>
                ))}
            </ul>
          )}
        </section>
      )}

      <fieldset className="rev-block" data-guide="grp-4" disabled={disabled}>
        <legend>학년도</legend>
        {chips.length > 0 && (
          <div className="rev-chips">
            {chips.map((chip) => (
              <button
                key={chip.year}
                type="button"
                className={chip.year === draft.academicYear ? 'rev-chip rev-chip--on' : 'rev-chip'}
                aria-pressed={chip.year === draft.academicYear}
                onClick={() => onDraftChange(setAcademicYear(draft, String(chip.year)))}
              >
                {chip.year} <span>{chip.sources.join(', ')}</span>
              </button>
            ))}
          </div>
        )}
        {chosenChip?.evidence && <p className="rev-muted rev-line">{chosenChip.evidence}</p>}
        <input
          className="rev-input rev-input--year"
          type="text"
          inputMode="numeric"
          aria-label="학년도 직접 입력"
          placeholder="학년도"
          maxLength={4}
          value={draft.academicYear ?? ''}
          onChange={(event) => onDraftChange(setAcademicYear(draft, event.target.value))}
        />
      </fieldset>

      {sameYear.length > 0 && (
        <fieldset className="rev-block" data-guide="grp-5" disabled={disabled}>
          <legend>대표 문서</legend>
          <p className="rev-strong">{draft.academicYear}학년도 문서가 {sameYear.length + 1}개예요</p>
          <div className="rev-options">
            <label className="rev-option">
              <input
                type="radio"
                name="rev-primary"
                checked={draft.yearPrimary}
                onChange={() => onDraftChange({ ...draft, yearPrimary: true })}
              />
              <span className="rev-option__text"><strong>이 문서</strong></span>
            </label>
            <label className="rev-option">
              <input
                type="radio"
                name="rev-primary"
                checked={!draft.yearPrimary}
                onChange={() => onDraftChange({ ...draft, yearPrimary: false })}
              />
              <span className="rev-option__text">
                <strong>{sameYear.map((row) => row.title).join(', ')}</strong>
              </span>
            </label>
          </div>
          <p className="rev-muted">안 고르면 그 해 표의 해 탭이 빠져요.</p>
        </fieldset>
      )}

      <div className="rev-block" data-guide="grp-6">
        <label className="rev-toggle">
          <input
            type="checkbox"
            role="switch"
            checked={draft.searchable}
            disabled={disabled}
            onChange={(event) => onDraftChange({ ...draft, searchable: event.target.checked })}
          />
          <span>검색에 넣기</span>
        </label>
        {!draft.searchable && <p className="rev-muted">표 조회만 되고 답의 근거로는 안 써요.</p>}
      </div>
    </div>
  )
}
