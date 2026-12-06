// 「묶음」 섹션(명세 9-4절): 묶음 목록과 묶음 하나를 읽고, 묶음 작업 → 미리 보기 → 반영 → 진행 확인,
// 되돌리기, 색인 맞추기를 잇는다. 그리기는 GroupsView, 미리 보기 시트는 preview/PreviewSheet가 맡는다.
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { getChange, listChanges, revertChange, syncIndex } from '../../../services/adminChecksApi.js'
import {
  applyGroupChange,
  getDocumentGroup,
  listDocumentGroups,
  previewGroupChange,
} from '../../../services/documentGroupApi.js'
import { FirstVisitGuide } from '../guide/FirstVisitGuide.jsx'
import { PreviewSheet } from '../preview/PreviewSheet.jsx'
import { GroupChangeSheet } from './GroupChangeSheet.jsx'
import { GroupsView } from './GroupsView.jsx'
import { buildPrimaryChange, CHANGE_SHEET_TITLES } from './groupChanges.js'
import { runCheckToEnd } from '../checkRunner.js'
import { checkSummaryText } from '../review/reviewChecks.js'
import { changeErrorText, changeList, errorCode } from './groupView.js'
import './admin-groups.css'

const LIST_PAGE_SIZE = 50
const RECENT_CHANGES = 5
const SEARCH_DELAY_MS = 250
// 반영 진행은 1초마다 읽는다(명세 6-4절 14번). 3분이 지나도 반영 중이면 기다리기를 멈추고 기록에서 보게 한다
const CHANGE_POLL_MS = 1000
const CHANGE_POLL_LIMIT = 180

const sleep = (ms) => new Promise((resolve) => window.setTimeout(resolve, ms))

export default function GroupsSection({ params, onNavigate }) {
  const groupKey = params?.groupKey ?? null
  const rootRef = useRef(null)
  const mountedRef = useRef(true)

  const [query, setQuery] = useState('')
  const [filters, setFilters] = useState({ multiOnly: false, missingYearOnly: false })
  const [listSize, setListSize] = useState(LIST_PAGE_SIZE)
  const [listKey, setListKey] = useState(0)
  const [list, setList] = useState({ status: 'loading', groups: [], total: 0, error: '' })

  const [detailKey, setDetailKey] = useState(0)
  const [detail, setDetail] = useState({ forKey: null, status: 'loading', data: null, error: '' })
  const [changes, setChanges] = useState({ forKey: null, status: 'loading', items: [] })
  const [selection, setSelection] = useState({ forKey: null, ids: [] })

  const [flow, setFlow] = useState(null)
  const [revert, setRevert] = useState(null)
  const [syncing, setSyncing] = useState(false)
  const [notice, setNotice] = useState(null)

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
    }
  }, [])

  // 묶음 목록: 찾는 글자는 잠깐 기다렸다가 서버에 묻는다(명세 10번 q)
  useEffect(() => {
    let cancelled = false
    const timerId = window.setTimeout(() => {
      listDocumentGroups({ q: query.trim(), size: listSize })
        .then((data) => {
          if (cancelled) return
          const groups = Array.isArray(data?.groups) ? data.groups : []
          setList({ status: 'done', groups, total: data?.total ?? groups.length, error: '' })
        })
        .catch((error) => {
          if (!cancelled) setList({ status: 'error', groups: [], total: 0, error: error.message })
        })
    }, SEARCH_DELAY_MS)
    return () => {
      cancelled = true
      window.clearTimeout(timerId)
    }
  }, [query, listSize, listKey])

  // 묶음 하나와 그 묶음의 최근 반영
  useEffect(() => {
    if (!groupKey) return undefined
    let cancelled = false
    getDocumentGroup(groupKey)
      .then((data) => {
        if (!cancelled) setDetail({ forKey: groupKey, status: 'done', data, error: '' })
      })
      .catch((error) => {
        if (!cancelled) setDetail({ forKey: groupKey, status: 'error', data: null, error: error.message })
      })
    listChanges({ groupKey, size: RECENT_CHANGES })
      .then((data) => {
        if (!cancelled) setChanges({ forKey: groupKey, status: 'done', items: changeList(data).slice(0, RECENT_CHANGES) })
      })
      .catch(() => {
        if (!cancelled) setChanges({ forKey: groupKey, status: 'error', items: [] })
      })
    return () => {
      cancelled = true
    }
  }, [groupKey, detailKey])

  // 다른 묶음의 값이 남아 보이지 않게 지금 묶음 것만 쓴다
  const detailStatus = detail.forKey === groupKey ? detail.status : 'loading'
  const detailData = detail.forKey === groupKey ? detail.data : null
  const changesStatus = changes.forKey === groupKey ? changes.status : 'loading'
  const selectedIds = selection.forKey === groupKey ? selection.ids : []

  const documentNames = useMemo(
    () => Object.fromEntries((detailData?.documents ?? []).map((item) => [item.documentId, item.originalName])),
    [detailData],
  )
  const groupKeys = useMemo(() => list.groups.map((group) => group.groupKey), [list.groups])

  const reloadAll = useCallback(() => {
    setListKey((current) => current + 1)
    setDetailKey((current) => current + 1)
  }, [])

  const openGroup = (nextKey) => {
    setNotice(null)
    setRevert(null)
    onNavigate?.('groups', nextKey ? { groupKey: nextKey } : {})
  }

  const retryList = () => {
    setList((current) => ({ ...current, status: 'loading' }))
    setListKey((current) => current + 1)
  }

  const retryDetail = () => {
    setDetail((current) => ({ ...current, status: 'loading' }))
    setDetailKey((current) => current + 1)
  }

  // 반영 하나가 끝날 때까지 읽는다. 화면을 떠나면 멈춘다
  const waitForChange = async (changeId) => {
    for (let tries = 0; tries < CHANGE_POLL_LIMIT; tries += 1) {
      const change = await getChange(changeId)
      if (change?.status !== 'APPLYING') return change
      await sleep(CHANGE_POLL_MS)
      if (!mountedRef.current) return null
    }
    return { id: changeId, status: 'APPLYING' }
  }

  // backend는 반영 뒤 검사를 돌리지 않으므로 반영이 끝난 묶음을 화면이 검사하고 알림에 한 줄을 붙인다
  const checkAfterApply = (checkGroupKey, successText) => {
    if (!checkGroupKey) return
    setNotice({ text: `${successText} 검사하고 있어요.` })
    runCheckToEnd({ scope: 'GROUP', groupKey: checkGroupKey, documentId: null, items: [] }, {
      isAlive: () => mountedRef.current,
    })
      .then((result) => {
        if (!result || !mountedRef.current) return
        setNotice((current) => (current?.text?.startsWith(successText) ? { text: `${successText} ${checkSummaryText(result)}` } : current))
      })
      .catch(() => {
        if (mountedRef.current) {
          setNotice((current) => (current?.text?.startsWith(successText) ? { text: `${successText} 검사하지 못했어요.` } : current))
        }
      })
  }

  const finishChange = (result, { successText, nextGroupKey = groupKey }) => {
    if (!mountedRef.current || !result) return false
    if (result.status === 'APPLIED') {
      setNotice({ text: successText })
      checkAfterApply(nextGroupKey, successText)
    } else if (result.status === 'MISMATCH') {
      setNotice({ tone: 'error', text: '반영했지만 색인이 DB와 어긋났어요. 「색인 맞추기」를 눌러 주세요.' })
    } else if (result.status === 'APPLYING') {
      setNotice({ text: '아직 반영하고 있어요. 최근 반영에서 확인해 주세요.' })
    } else {
      return false
    }
    setSelection({ forKey: null, ids: [] })
    if (nextGroupKey !== groupKey) {
      onNavigate?.('groups', nextGroupKey ? { groupKey: nextGroupKey } : {})
      setListKey((current) => current + 1)
    } else {
      reloadAll()
    }
    return true
  }

  const failedText = (result) => (result?.error ? `반영하지 못했어요. ${result.error}` : '반영하지 못했어요. 바뀐 것은 없어요.')

  const startPreview = async (change, title) => {
    setNotice(null)
    setFlow({ stage: 'preview', change, title, status: 'loading', preview: null, errorText: '' })
    try {
      const preview = await previewGroupChange(change)
      if (mountedRef.current) setFlow((current) => (current?.change === change ? { ...current, status: 'ready', preview } : current))
    } catch (error) {
      if (mountedRef.current) {
        setFlow((current) => (current?.change === change ? { ...current, status: 'error', errorText: changeErrorText(error) } : current))
      }
    }
  }

  const applyFlow = async () => {
    const change = flow?.change
    if (!change) return
    setFlow((current) => ({ ...current, status: 'applying', errorText: '' }))
    try {
      const started = await applyGroupChange(change)
      const result = await waitForChange(started.changeId)
      // 합치기와 이름 고치기는 지금 묶음이 사라지므로 받는 묶음으로 간다
      const nextGroupKey = change.type === 'MERGE' ? change.toGroupKey : groupKey
      if (finishChange(result, { successText: '반영했어요.', nextGroupKey })) {
        setFlow(null)
      } else if (mountedRef.current && result) {
        setFlow((current) => ({ ...current, status: 'failed', errorText: failedText(result) }))
      }
    } catch (error) {
      if (mountedRef.current) setFlow((current) => ({ ...current, status: 'failed', errorText: changeErrorText(error) }))
    }
  }

  const retryPreview = () => {
    if (flow?.change) startPreview(flow.change, flow.title)
  }

  const closeFlow = useCallback(() => setFlow(null), [])

  const handleAction = (type) => setFlow({ stage: 'input', type })

  const handlePrimary = (academicYear, documentId) => {
    const change = buildPrimaryChange({ groupKey, academicYear, documentId })
    startPreview(change, documentId == null ? `${academicYear}학년도 대표 풀기` : `${academicYear}학년도 대표 문서`)
  }

  const toggleDocument = (documentId) => {
    setSelection((current) => {
      const ids = current.forKey === groupKey ? current.ids : []
      return {
        forKey: groupKey,
        ids: ids.includes(documentId) ? ids.filter((id) => id !== documentId) : [...ids, documentId],
      }
    })
  }

  const confirmRevert = async (change) => {
    setRevert({ changeId: change.id, running: true, error: '' })
    try {
      const started = await revertChange(change.id)
      const result = await waitForChange(started.changeId)
      if (finishChange(result, { successText: '직전 상태로 되돌렸어요.' })) {
        setRevert(null)
      } else if (mountedRef.current && result) {
        setRevert({ changeId: change.id, running: false, error: failedText(result) })
      }
    } catch (error) {
      if (mountedRef.current) setRevert({ changeId: change.id, running: false, error: changeErrorText(error) })
    }
  }

  const handleSyncIndex = async (documentIds) => {
    setSyncing(true)
    setNotice(null)
    try {
      const started = await syncIndex(documentIds)
      const result = await waitForChange(started.changeId)
      if (!finishChange(result, { successText: '색인을 DB 값에 맞췄어요.' }) && mountedRef.current && result) {
        setNotice({ tone: 'error', text: failedText(result) })
      }
    } catch (error) {
      if (mountedRef.current) {
        setNotice({ tone: 'error', text: errorCode(error) ? changeErrorText(error) : error.message })
      }
    } finally {
      if (mountedRef.current) setSyncing(false)
    }
  }

  const busy = flow?.status === 'applying' || Boolean(revert?.running) || syncing
  const selectedDocuments = (detailData?.documents ?? []).filter((item) => selectedIds.includes(item.documentId))
  const ready = list.status !== 'loading' && (!groupKey || detailStatus !== 'loading')

  return (
    <section ref={rootRef} className="admin-view admin-groups" aria-labelledby="admin-groups-title">
      <div className="admin-section__header">
        <div>
          <p>Groups</p>
          <h1 id="admin-groups-title">묶음 관리</h1>
        </div>
      </div>

      <GroupsView
        list={{
          groups: list.groups,
          status: list.status,
          errorText: list.error,
          total: list.total,
          query,
          filters,
          activeGroupKey: groupKey,
          onQueryChange: setQuery,
          onToggleFilter: (name) => setFilters((current) => ({ ...current, [name]: !current[name] })),
          onShowMultiFirst: () => setFilters((current) => ({ ...current, multiOnly: true })),
          onOpenGroup: openGroup,
          onLoadMore: () => setListSize((current) => current + LIST_PAGE_SIZE),
          onRetry: retryList,
        }}
        detail={groupKey ? {
          detail: detailData ?? { groupKey },
          status: detailStatus,
          errorText: detail.error,
          changes: changes.forKey === groupKey ? changes.items : [],
          changesStatus,
          selectedIds,
          busy,
          syncing,
          revert,
          notice,
          onBack: () => openGroup(null),
          onRetry: retryDetail,
          onToggleDocument: toggleDocument,
          onPrimaryChange: handlePrimary,
          onAction: handleAction,
          onSyncIndex: handleSyncIndex,
          onRevert: (change) => setRevert({ changeId: change.id, running: false, error: '' }),
          onConfirmRevert: confirmRevert,
          onCancelRevert: () => setRevert(null),
        } : null}
      />

      {flow?.stage === 'input' && (
        <GroupChangeSheet
          type={flow.type}
          groupKey={groupKey}
          documents={selectedDocuments}
          groupKeys={groupKeys}
          onClose={closeFlow}
          onPreview={(change) => startPreview(change, CHANGE_SHEET_TITLES[flow.type])}
        />
      )}

      {flow?.stage === 'preview' && (
        <PreviewSheet
          title={flow.title}
          status={flow.status}
          preview={flow.preview}
          documentNames={documentNames}
          errorText={flow.errorText}
          onApply={applyFlow}
          onRetry={retryPreview}
          onClose={closeFlow}
        />
      )}

      <FirstVisitGuide screen="groups" rootRef={rootRef} ready={ready} />
    </section>
  )
}
