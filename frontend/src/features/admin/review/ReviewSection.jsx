// 검토 섹션(명세 9-3절). 데이터를 읽고 쓰는 쪽이다. 그리기는 ReviewView가 한다.
// 고치면 1초 뒤 자동 저장(PUT decision DRAFT), 「반영」은 미리 보기 시트 → APPROVE 저장 → 반영 → 1초마다 진행 읽기.
import { useCallback, useEffect, useRef, useState } from 'react'
import { listDocuments } from '../../../services/documentApi.js'
import {
  applyDocumentReview,
  createReviewCandidates,
  getDocumentReview,
  getInheritedNotes,
  previewDocumentReview,
  saveDocumentReview,
  uploadOriginalFile,
} from '../../../services/adminReviewApi.js'
import { getChange, revertChange, syncIndex } from '../../../services/adminChecksApi.js'
import { runCheckToEnd } from '../checkRunner.js'
import { changeErrorText } from '../groups/groupView.js'
import { FirstVisitGuide } from '../guide/FirstVisitGuide.jsx'
import { PreviewSheet } from '../preview/PreviewSheet.jsx'
import { buildCheckRequest, CHECK_ITEMS, defaultCheckScope } from './reviewChecks.js'
import { applyInherited, buildNotesDraft, countInheritChanges, notesFromTables } from './noteRanges.js'
import { NotesTab } from './NotesTab.jsx'
import { buildDraftBody, draftFromReview, isStaleDraftError, memberRows, toggleMember } from './reviewDraft.js'
import { ReviewView } from './ReviewView.jsx'
import './admin-review.css'

const SAVE_DELAY_MS = 1000
const CHANGE_POLL_MS = 1000
const CANDIDATES_POLL_MS = 2000
const CANDIDATES_POLL_LIMIT = 90 // 2초 × 90 = 3분
const SEARCH_LIMIT = 8

const wait = (ms) => new Promise((resolve) => window.setTimeout(resolve, ms))

function ReviewScreen({ documentId, onNavigate }) {
  const rootRef = useRef(null)
  const aliveRef = useRef(true)
  const [load, setLoad] = useState({ status: 'loading', data: null, error: '' })
  const [draft, setDraft] = useState(null)
  const draftRef = useRef(null)
  const versionRef = useRef(0)
  const dirtyRef = useRef(false)
  const saveTimerRef = useRef(null)
  const saveChainRef = useRef(Promise.resolve())
  const [save, setSave] = useState({ status: 'saved', error: '' })
  const [tab, setTab] = useState('group')
  const [sheet, setSheet] = useState(null)
  const [apply, setApply] = useState({ status: 'idle' })
  const [rejectAsk, setRejectAsk] = useState(false)
  const [known, setKnown] = useState({})
  const [search, setSearch] = useState({ query: '', status: 'idle', results: [], error: '' })
  const documentsCacheRef = useRef(null)
  const [checkScope, setCheckScope] = useState(null)
  const [checkItems, setCheckItems] = useState(() => CHECK_ITEMS.map((item) => item.id))
  const [checkRun, setCheckRun] = useState({ status: 'idle', result: null, error: '' })
  const [syncState, setSyncState] = useState({})
  const [inherit, setInherit] = useState({ status: 'idle' })
  const [upload, setUpload] = useState({ status: 'idle', error: '' })

  useEffect(() => {
    aliveRef.current = true
    return () => {
      aliveRef.current = false
    }
  }, [])

  const adopt = useCallback((data, { keepDraft = false } = {}) => {
    setLoad({ status: 'done', data, error: '' })
    versionRef.current = data?.review?.draftVersion ?? 0
    if (!keepDraft) {
      const next = draftFromReview(data)
      draftRef.current = next
      setDraft(next)
      dirtyRef.current = false
      setSave({ status: 'saved', error: '' })
    }
  }, [])

  const fetchReview = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoad((current) => ({ ...current, status: 'loading', error: '' }))
    try {
      const data = await getDocumentReview(documentId)
      if (aliveRef.current) adopt(data)
      return data
    } catch (error) {
      if (aliveRef.current && !silent) setLoad({ status: 'error', data: null, error: error.message })
      return null
    }
  }, [documentId, adopt])

  useEffect(() => {
    // 처음 한 번 읽는다. 상태는 응답이 온 뒤에만 바뀐다(처음 상태가 이미 「불러오는 중」)
    let cancelled = false
    getDocumentReview(documentId)
      .then((data) => {
        if (!cancelled) adopt(data)
      })
      .catch((error) => {
        if (!cancelled) setLoad({ status: 'error', data: null, error: error.message })
      })
    return () => {
      cancelled = true
    }
  }, [documentId, adopt])

  // 저장은 줄을 세워 하나씩 보낸다(앞 저장의 draftVersion을 받아야 다음 저장이 맞다)
  const saveNow = useCallback((decision = 'DRAFT') => {
    window.clearTimeout(saveTimerRef.current)
    const run = async () => {
      const value = draftRef.current
      if (!value) return null
      if (decision === 'DRAFT' && !dirtyRef.current) return null
      if (aliveRef.current) setSave({ status: 'saving', error: '' })
      try {
        const saved = await saveDocumentReview(documentId, buildDraftBody(documentId, value, versionRef.current, decision))
        // PUT 응답은 GET과 같은 검토 화면 전체다(새 판 번호는 review.draftVersion)
        versionRef.current = saved?.review?.draftVersion ?? versionRef.current + 1
        if (draftRef.current === value) dirtyRef.current = false
        if (aliveRef.current) setSave({ status: dirtyRef.current ? 'pending' : 'saved', error: '' })
        return saved
      } catch (error) {
        if (aliveRef.current) {
          setSave({ status: isStaleDraftError(error) ? 'stale' : 'error', error: error.message })
        }
        throw error
      }
    }
    const next = saveChainRef.current.catch(() => null).then(run)
    saveChainRef.current = next
    return next
  }, [documentId])

  // 섹션을 떠날 때 저장 전 고침이 있으면 보낸다
  useEffect(() => () => {
    if (dirtyRef.current) saveNow().catch(() => null)
  }, [saveNow])

  const editDraft = useCallback((next) => {
    draftRef.current = next
    setDraft(next)
    dirtyRef.current = true
    setSave((current) => (current.status === 'stale' ? current : { status: 'pending', error: '' }))
    window.clearTimeout(saveTimerRef.current)
    saveTimerRef.current = window.setTimeout(() => {
      saveNow().catch(() => null)
    }, SAVE_DELAY_MS)
  }, [saveNow])

  // 후보를 만드는 중이면 2초마다 다시 읽는다(최대 3분). 관리자가 고친 초안은 덮지 않는다
  const candidatesRunning = load.data?.review?.candidatesStatus === 'RUNNING'
  useEffect(() => {
    if (!candidatesRunning) return undefined
    let cancelled = false
    ;(async () => {
      for (let tries = 0; tries < CANDIDATES_POLL_LIMIT; tries += 1) {
        await wait(CANDIDATES_POLL_MS)
        if (cancelled) return
        try {
          const data = await getDocumentReview(documentId)
          if (cancelled) return
          if (data?.review?.candidatesStatus !== 'RUNNING') {
            adopt(data, { keepDraft: dirtyRef.current })
            return
          }
        } catch {
          // 한 번 못 읽어도 다음 차례에 다시 읽는다
        }
      }
    })()
    return () => {
      cancelled = true
    }
  }, [candidatesRunning, documentId, adopt])

  const createCandidates = async () => {
    try {
      await createReviewCandidates(documentId)
      setLoad((current) => ({
        ...current,
        data: { ...current.data, review: { ...(current.data?.review ?? {}), candidatesStatus: 'RUNNING', candidatesError: null } },
      }))
    } catch (error) {
      setLoad((current) => ({
        ...current,
        data: { ...current.data, review: { ...(current.data?.review ?? {}), candidatesStatus: 'FAILED', candidatesError: error.message } },
      }))
    }
  }

  const openPreview = async () => {
    setSheet({ status: 'loading', preview: null, error: '' })
    try {
      await saveNow()
      const preview = await previewDocumentReview(documentId)
      if (aliveRef.current) setSheet({ status: 'ready', preview, error: '' })
    } catch (error) {
      if (aliveRef.current) setSheet({ status: 'error', preview: null, error: error.message })
    }
  }

  // 반영 기록을 1초마다 읽어 APPLYING이 끝나기를 기다린다
  const followChange = async (changeId) => {
    for (;;) {
      if (!aliveRef.current) return null
      const change = await getChange(changeId)
      if (change?.status !== 'APPLYING') return change
      await wait(CHANGE_POLL_MS)
    }
  }

  const finishChange = (change, doneStatus) => {
    if (change?.status === 'MISMATCH') {
      setApply({ status: 'mismatch', change })
    } else if (change?.status === 'FAILED') {
      setApply({ status: 'failed', change, error: change.error })
    } else {
      setApply({ status: doneStatus, change })
    }
  }

  const runApply = async () => {
    setSheet(null)
    setApply({ status: 'saving' })
    try {
      await saveNow()
      await saveNow('APPROVE')
      const started = await applyDocumentReview(documentId)
      setApply({ status: 'applying', changeId: started.changeId })
      const change = await followChange(started.changeId)
      if (!aliveRef.current || !change) return
      finishChange(change, 'applied')
      await fetchReview({ silent: true })
      // backend는 반영 뒤 검사를 돌리지 않으므로 화면이 이 문서(묶음이 있으면 그 묶음)를 검사한다
      if (change.status === 'APPLIED' && aliveRef.current) await runChecks()
    } catch (error) {
      if (aliveRef.current) setApply({ status: 'failed', error: changeErrorText(error) })
    }
  }

  const runRevert = async () => {
    const changeId = apply.change?.id
    if (changeId == null) return
    setApply({ status: 'reverting', change: apply.change })
    try {
      const started = await revertChange(changeId)
      const change = await followChange(started.changeId)
      if (!aliveRef.current || !change) return
      finishChange(change, 'reverted')
      await fetchReview({ silent: true })
    } catch (error) {
      if (aliveRef.current) setApply({ status: 'failed', change: apply.change, error: changeErrorText(error) })
    }
  }

  const confirmReject = async () => {
    setRejectAsk(false)
    try {
      await saveNow('REJECT')
      await fetchReview({ silent: true })
    } catch {
      // 저장 줄(SaveLine)이 오류를 보인다
    }
  }

  const syncDocuments = async (ids) => {
    ids.forEach((id) => setSyncState((current) => ({ ...current, [id]: 'running' })))
    try {
      await syncIndex(ids)
      ids.forEach((id) => setSyncState((current) => ({ ...current, [id]: 'done' })))
    } catch (error) {
      ids.forEach((id) => setSyncState((current) => ({ ...current, [id]: undefined })))
      setCheckRun((current) => ({ ...current, error: error.message }))
    }
  }

  const runChecks = async () => {
    const groupKey = draftRef.current?.groupKey?.trim() || load.data?.current?.groupKey || null
    const scope = checkScope ?? defaultCheckScope(groupKey)
    setCheckRun((current) => ({ status: 'running', result: current.result, error: '' }))
    try {
      const result = await runCheckToEnd(buildCheckRequest({ scope, documentId, groupKey, items: checkItems }), {
        isAlive: () => aliveRef.current,
        onProgress: (progress) => setCheckRun({ status: 'running', result: progress, error: '' }),
      })
      if (!result || !aliveRef.current) return
      if (result.status === 'FAILED') {
        setCheckRun({ status: 'error', result: null, error: '검사하지 못했어요. 다시 검사해 주세요.' })
      } else {
        setCheckRun({ status: 'done', result, error: '' })
      }
    } catch (error) {
      if (aliveRef.current) setCheckRun({ status: 'error', result: null, error: error.message })
    }
  }

  const searchDocuments = async (query) => {
    const text = query.trim()
    if (!text) return
    setSearch((current) => ({ ...current, status: 'loading', error: '' }))
    try {
      documentsCacheRef.current ??= await listDocuments()
      const results = (documentsCacheRef.current ?? [])
        .filter((item) => item.id !== documentId && item.originalName?.includes(text))
        .slice(0, SEARCH_LIMIT)
      setSearch((current) => ({ ...current, status: 'done', results }))
    } catch (error) {
      setSearch((current) => ({ ...current, status: 'error', results: [], error: error.message }))
    }
  }

  const addMember = (item) => {
    setKnown((current) => ({
      ...current,
      [item.id]: { title: item.originalName, academicYear: item.academicYear ?? null, postedAt: item.createdAt?.slice(0, 10) ?? null },
    }))
    if (!draftRef.current.memberIds.includes(item.id)) editDraft(toggleMember(draftRef.current, item.id))
  }

  const tables = load.data?.tables ?? []
  // 열린 검토가 없는 기존 문서는 초안에 주석이 없다. 지금 대장으로 채워 보이고, 고치면 초안에 넣는다
  const notes = draft?.notes ?? notesFromTables(tables)
  const editNotes = (next) => editDraft({ ...draftRef.current, notes: buildNotesDraft(next, tables) })

  // 물려받을 문서: 고른 묶음의 다른 판(학년도가 큰 것부터). 명세 16절 7번의 기본값을 맨 앞에
  const inheritOptions = () => {
    const rows = memberRows(load.data?.review?.candidates?.group ?? [], draftRef.current, known)
      .filter((row) => row.checked)
      .sort((a, b) => (b.academicYear ?? 0) - (a.academicYear ?? 0))
    const preferred = load.data?.review?.candidates?.notesInheritedFrom?.documentId
    return [...rows].sort((a, b) => (b.documentId === preferred) - (a.documentId === preferred))
  }

  const pickInherit = async (fromDocumentId) => {
    setInherit({ status: 'loading' })
    try {
      const result = await getInheritedNotes(documentId, fromDocumentId)
      if (!aliveRef.current) return
      setInherit({
        status: 'confirm', result,
        changes: countInheritChanges(notes, result),
        unmatched: result?.unmatchedTables?.length ?? 0,
      })
    } catch (error) {
      if (aliveRef.current) setInherit({ status: 'error', error: error.message })
    }
  }

  const confirmInherit = () => {
    if (inherit.result) editNotes(applyInherited(notes, inherit.result))
    setInherit({ status: 'idle' })
  }

  const uploadOriginal = async (file) => {
    setUpload({ status: 'loading', error: '' })
    try {
      await uploadOriginalFile(documentId, file)
      if (!aliveRef.current) return
      setUpload({ status: 'idle', error: '' })
      await fetchReview({ silent: true })
    } catch (error) {
      if (aliveRef.current) setUpload({ status: 'error', error: error.message })
    }
  }

  if (load.status === 'loading' && !load.data) {
    return <p className="rev-state">검토를 불러오는 중이에요.</p>
  }
  if (load.status === 'error') {
    return (
      <div className="rev-state rev-state--error">
        <p>{load.error}</p>
        <button type="button" className="rev-button" onClick={() => fetchReview()}>다시 시도</button>
      </div>
    )
  }

  const groupKey = draft?.groupKey?.trim() || load.data?.current?.groupKey || null
  return (
    <div ref={rootRef}>
      <ReviewView
        data={load.data}
        draft={draft}
        tab={tab}
        save={save}
        apply={apply}
        rejectAsk={rejectAsk}
        onTabChange={setTab}
        onApply={openPreview}
        onPreview={openPreview}
        onReject={() => setRejectAsk(true)}
        onRejectCancel={() => setRejectAsk(false)}
        onRejectConfirm={confirmReject}
        onReload={() => fetchReview()}
        onRetrySave={() => {
          dirtyRef.current = true
          saveNow().catch(() => null)
        }}
        onCreateCandidates={createCandidates}
        onRevert={runRevert}
        onRetryApply={openPreview}
        onSyncIndex={() => syncDocuments([documentId])}
        notesTab={(
          <NotesTab
            tables={tables}
            tablesError={load.data?.tablesError ?? null}
            notes={notes}
            editable={load.data?.editable?.notes !== false && save.status !== 'stale'}
            inheritOptions={inherit.status === 'idle' ? [] : inheritOptions()}
            inherit={inherit}
            upload={upload}
            onNotesChange={editNotes}
            onInheritOpen={() => setInherit({ status: 'pick' })}
            onInheritPick={pickInherit}
            onInheritConfirm={confirmInherit}
            onInheritCancel={() => setInherit({ status: 'idle' })}
            onUploadOriginal={uploadOriginal}
          />
        )}
        groupTab={{
          known,
          search,
          onDraftChange: editDraft,
          onSearchQueryChange: (query) => setSearch((current) => ({ ...current, query })),
          onSearch: searchDocuments,
          onAddMember: addMember,
        }}
        checksTab={{
          scope: checkScope ?? defaultCheckScope(groupKey),
          items: checkItems,
          run: checkRun,
          syncState,
          onScopeChange: setCheckScope,
          onItemsChange: setCheckItems,
          onRun: runChecks,
          onOpenDocument: (id) => onNavigate?.('review', { documentId: id }),
          onOpenGroup: (key) => onNavigate?.('groups', { groupKey: key }),
          onSync: (id) => syncDocuments([id]),
        }}
      />
      {sheet && (
        <PreviewSheet
          status={sheet.status}
          preview={sheet.preview}
          errorText={sheet.error}
          onApply={runApply}
          onRetry={openPreview}
          onClose={() => setSheet(null)}
        />
      )}
      <FirstVisitGuide screen="review" rootRef={rootRef} ready={load.status === 'done'} />
      {tab === 'notes' && <FirstVisitGuide screen="notes" rootRef={rootRef} ready={load.status === 'done' && tables.length > 0} />}
      {tab === 'checks' && <FirstVisitGuide screen="checks" rootRef={rootRef} ready={load.status === 'done'} />}
    </div>
  )
}

export default function ReviewSection({ params = {}, onNavigate }) {
  const documentId = Number(params.documentId)
  return (
    <section className="admin-view admin-review" aria-labelledby="admin-review-title">
      {Number.isInteger(documentId) && documentId > 0
        ? <ReviewScreen key={documentId} documentId={documentId} onNavigate={onNavigate} />
        : (
          <div className="rev-state">
            <h1 id="admin-review-title" className="rev-state__title">검토할 문서를 골라 주세요</h1>
            <button type="button" className="rev-button rev-button--primary" onClick={() => onNavigate?.('documents')}>
              문서 목록
            </button>
          </div>
        )}
    </section>
  )
}
