import { lazy, Suspense, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { logout } from '../../services/authApi.js'
import { createCategory, listCategories } from '../../services/categoryApi.js'
import {
  deleteDocument,
  getDocumentProgress,
  listDocumentChunks,
  listDocuments,
  uploadDocument,
} from '../../services/documentApi.js'
import { getFeedbackStats } from '../../services/feedbackStatsApi.js'
import { getUnansweredQuestions } from '../../services/chatAdminApi.js'
import { syncIndex } from '../../services/adminChecksApi.js'
import { createReviewCandidates, getDocumentReview } from '../../services/adminReviewApi.js'
import { getPromptConfig, updatePromptConfig } from '../../services/promptApi.js'
import inqLogoUrl from '../../images/inq-logo.png'
import inqSymbolUrl from '../../images/inq-symbol.png'
import { UnansweredQuestions } from './UnansweredQuestions.jsx'
import { buildSectionQuery, findSection, menuSections, readSectionQuery } from './adminSections.js'
import { DocumentsView } from './documents/DocumentsView.jsx'
import { countPendingDocuments } from './documents/documentStatus.js'
import { EMPTY_UPLOAD_SOURCE, hasUploadExtension, UPLOAD_FORMAT_LABEL } from './documents/uploadFiles.js'
import { FirstVisitGuide } from './guide/FirstVisitGuide.jsx'

const PROCESSING_FAILED_MESSAGE = '문서 색인 처리에 실패했습니다.'
// 후보(추천) 만들기가 끝났는지 읽는 간격과 최대 대기
const CANDIDATES_POLL_MS = 2000
const CANDIDATES_TIMEOUT_MS = 3 * 60 * 1000

// 섹션 지도에서 load가 있는 섹션은 처음 열 때 불러온다. 같은 컴포넌트를 다시 만들지 않게 모듈에 둔다
const lazySections = new Map()
function lazySection(section) {
  if (!lazySections.has(section.id)) {
    lazySections.set(section.id, lazy(section.load))
  }
  return lazySections.get(section.id)
}

function formatDateTime(value) {
  if (!value) return '저장 전'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '저장 전'
  return new Intl.DateTimeFormat('ko-KR', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

function formatDuration(durationMs) {
  if (!Number.isFinite(durationMs) || durationMs < 0) return null
  if (durationMs < 1000) return `${durationMs}ms`

  const totalSeconds = durationMs / 1000
  if (totalSeconds < 60) return `${totalSeconds.toFixed(1)}초`

  const minutes = Math.floor(totalSeconds / 60)
  const seconds = Math.round(totalSeconds % 60).toString().padStart(2, '0')
  return `${minutes}분 ${seconds}초`
}

function sleep(ms) {
  return new Promise((resolve) => window.setTimeout(resolve, ms))
}

function clampPercent(value) {
  const percent = Number(value)
  if (!Number.isFinite(percent)) return 0
  return Math.min(100, Math.max(0, Math.round(percent)))
}

function resolveUploadProgressCeiling(progress) {
  const targetPercent = clampPercent(progress?.percent ?? 0)
  if (progress?.status === 'completed' || progress?.status === 'failed') return 100
  if (targetPercent >= 95) return 99
  if (targetPercent >= 90) return 97
  if (targetPercent >= 70) return 92
  if (targetPercent >= 30) return 86
  if (targetPercent >= 18) return 34
  if (targetPercent >= 5) return 18
  return Math.max(targetPercent, 3)
}

function formatPercent(rate) {
  const percent = Number(rate) * 100
  if (!Number.isFinite(percent)) return '0%'
  return `${Math.round(percent)}%`
}

// 「할 일」 줄 끝의 이동 표시
function ChevronIcon() {
  return (
    <svg className="admin-todo__chevron" viewBox="0 0 24 24" width="20" height="20" aria-hidden="true">
      <path d="M9 6l6 6-6 6" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  )
}

function AdminDashboardPage() {
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()
  const { sectionId: activeSection, params: sectionParams } = readSectionQuery(searchParams.toString())
  const documentsRootRef = useRef(null)
  const fileInputRef = useRef(null)
  const displayedUploadProgressPercentRef = useRef(0)
  const [documents, setDocuments] = useState([])
  const [categories, setCategories] = useState([])
  const [feedbackStats, setFeedbackStats] = useState({
    totalCount: 0,
    positiveCount: 0,
    negativeCount: 0,
    positiveRate: 0,
  })
  // 대시보드 「할 일」에 보일 확인할 질문 수(거절 문장만 나간 답과 싫어요를 받은 답). 조회에 실패하면 null로 두고 그 줄을 보이지 않는다
  const [unansweredTotal, setUnansweredTotal] = useState(null)
  const [selectedCategory, setSelectedCategory] = useState('전체')
  const [selectedFile, setSelectedFile] = useState(null)
  const [selectedUploadCategoryId, setSelectedUploadCategoryId] = useState('')
  // 업로드 '추가 정보(선택)': 원래 주소·게시일·학년도(#126). 대량 업로드 명령과 같은 API 칸을 쓴다
  const [uploadSource, setUploadSource] = useState(EMPTY_UPLOAD_SOURCE)
  const [categoryName, setCategoryName] = useState('')
  const [message, setMessage] = useState('')
  const [errorMessage, setErrorMessage] = useState('')
  const [lastUploadSummary, setLastUploadSummary] = useState(null)
  const [uploadProgress, setUploadProgress] = useState(null)
  const [displayedUploadProgressPercent, setDisplayedUploadProgressPercent] = useState(0)
  const [isLoading, setIsLoading] = useState(true)
  const [isUploading, setIsUploading] = useState(false)
  const [isUploadDragActive, setIsUploadDragActive] = useState(false)
  const [isDeleting, setIsDeleting] = useState(false)
  const [isRailCollapsed, setIsRailCollapsed] = useState(false)
  const [documentFilter, setDocumentFilter] = useState('all')
  const [documentQuery, setDocumentQuery] = useState('')
  const [listErrorMessage, setListErrorMessage] = useState('')
  // 문서 id → 'running' | 'failed'. 올린 뒤 후보(추천)를 만드는 동안 행에 보인다
  const [candidateStates, setCandidateStates] = useState({})
  const [syncingIds, setSyncingIds] = useState([])
  const [deleteTarget, setDeleteTarget] = useState(null)
  const [selectedDocument, setSelectedDocument] = useState(null)
  const [documentChunks, setDocumentChunks] = useState([])
  const [isChunksLoading, setIsChunksLoading] = useState(false)
  const [chunksErrorMessage, setChunksErrorMessage] = useState('')
  const [promptConfig, setPromptConfig] = useState(null)
  const [systemPrompt, setSystemPrompt] = useState('')
  const [promptMessage, setPromptMessage] = useState('')
  const [promptErrorMessage, setPromptErrorMessage] = useState('')
  const [isPromptLoading, setIsPromptLoading] = useState(true)
  const [isPromptSaving, setIsPromptSaving] = useState(false)
  const [isLoggingOut, setIsLoggingOut] = useState(false)

  const hasProcessingDocuments = useMemo(
    () => documents.some((document) => document.processingStatus === 'PROCESSING'),
    [documents],
  )

  const activeSectionEntry = findSection(activeSection)
  const LoadedSection = activeSectionEntry?.load ? lazySection(activeSectionEntry) : null

  const pendingCount = countPendingDocuments(documents)
  const totalChunks = documents.reduce((sum, document) => sum + (document.chunkCount ?? 0), 0)
  const isPromptDirty = systemPrompt !== (promptConfig?.systemPrompt ?? '')
  const uploadProgressCeiling = resolveUploadProgressCeiling(uploadProgress)

  const updateDisplayedUploadProgressPercent = (updater) => {
    const currentPercent = displayedUploadProgressPercentRef.current
    const nextPercent = typeof updater === 'function' ? updater(currentPercent) : updater
    const normalizedPercent = clampPercent(nextPercent)
    displayedUploadProgressPercentRef.current = normalizedPercent
    setDisplayedUploadProgressPercent(normalizedPercent)
  }

  // 섹션을 주소 쿼리와 잇는다(?section=review&documentId=912). 새로고침에도 남는다
  const goToSection = (sectionId, params = {}) => {
    setSearchParams(new URLSearchParams(buildSectionQuery(sectionId, params)))
  }

  const loadDashboard = async ({ silent = false, throwOnError = false } = {}) => {
    if (!silent) {
      setIsLoading(true)
      setErrorMessage('')
      setListErrorMessage('')
    }

    try {
      const [nextDocuments, nextCategories, nextFeedbackStats] = await Promise.all([
        listDocuments(),
        listCategories(),
        getFeedbackStats(),
      ])
      const normalizedDocuments = Array.isArray(nextDocuments) ? nextDocuments : []
      setDocuments(normalizedDocuments)
      setCategories(Array.isArray(nextCategories) ? nextCategories : [])
      setFeedbackStats(nextFeedbackStats ?? {
        totalCount: 0,
        positiveCount: 0,
        negativeCount: 0,
        positiveRate: 0,
      })
      return normalizedDocuments
    } catch (error) {
      if (!silent) {
        setErrorMessage(error.message)
        setListErrorMessage(error.message)
      }
      if (throwOnError) {
        throw error
      }
      return []
    } finally {
      if (!silent) {
        setIsLoading(false)
      }
    }
  }

  const loadUnansweredTotal = async () => {
    try {
      const result = await getUnansweredQuestions({ page: 0, size: 1 })
      setUnansweredTotal(typeof result?.total === 'number' ? result.total : null)
    } catch {
      setUnansweredTotal(null)
    }
  }

  const refreshDashboard = () => {
    loadDashboard()
    loadUnansweredTotal()
  }

  const openPendingDocuments = () => {
    setDocumentFilter('pending')
    goToSection('documents')
  }

  const loadPromptConfig = async () => {
    setIsPromptLoading(true)
    setPromptErrorMessage('')

    try {
      const nextPromptConfig = await getPromptConfig()
      setPromptConfig(nextPromptConfig)
      setSystemPrompt(nextPromptConfig?.systemPrompt ?? '')
    } catch (error) {
      setPromptErrorMessage(error.message)
    } finally {
      setIsPromptLoading(false)
    }
  }

  useEffect(() => {
    loadDashboard()
    loadUnansweredTotal()
    loadPromptConfig()
  }, [])

  useEffect(() => {
    if (!isUploading) {
      updateDisplayedUploadProgressPercent(0)
      return undefined
    }

    const intervalId = window.setInterval(() => {
      updateDisplayedUploadProgressPercent((currentPercent) => {
        if (currentPercent >= uploadProgressCeiling) {
          return currentPercent
        }
        return currentPercent + 1
      })
    }, 180)

    return () => window.clearInterval(intervalId)
  }, [isUploading, uploadProgressCeiling])

  useEffect(() => {
    if (!hasProcessingDocuments || isUploading) return undefined

    const intervalId = window.setInterval(() => {
      loadDashboard({ silent: true })
    }, 2500)

    return () => window.clearInterval(intervalId)
  }, [hasProcessingDocuments, isUploading])

  const waitForDocumentProcessing = async (documentId) => {
    const startedAt = Date.now()
    const timeoutMs = 20 * 60 * 1000

    while (Date.now() - startedAt < timeoutMs) {
      const progress = await getDocumentProgress(documentId)
      setUploadProgress(progress)

      if (progress?.status === 'failed') {
        // 백엔드가 저장한 실패 이유(예: 암호가 걸린 HWP)를 그대로 보여 담당자가 스스로 고칠 수 있게 한다
        throw new Error(progress?.message || PROCESSING_FAILED_MESSAGE)
      }

      if (progress?.status === 'completed' || clampPercent(progress?.percent) >= 100) {
        const nextDocuments = await loadDashboard({ silent: true, throwOnError: true })
        const targetDocument = nextDocuments.find((document) => String(document.id) === String(documentId))

        if (targetDocument?.processingStatus === 'READY' || targetDocument?.processingStatus == null) {
          return targetDocument
        }

        if (targetDocument?.processingStatus === 'FAILED') {
          throw new Error(targetDocument.processingError || PROCESSING_FAILED_MESSAGE)
        }
      }

      await sleep(700)
    }

    throw new Error('문서 처리 결과 확인 시간이 초과되었습니다. 목록을 새로고침해 상태를 확인해 주세요.')
  }

  const showUploadComplete = (document) => {
    setLastUploadSummary({
      originalName: document?.originalName ?? '',
      chunkCount: document?.chunkCount ?? 0,
      processingDurationMs: document?.processingDurationMs ?? null,
    })
    setUploadProgress({ percent: 100, message: '문서 처리가 완료되었습니다.', status: 'completed' })
    setMessage('문서 처리가 완료되었습니다.')
  }

  const finishUploadProgress = async () => {
    setUploadProgress({ percent: 100, message: '문서 처리가 완료되었습니다.', status: 'completed' })

    while (displayedUploadProgressPercentRef.current < 100) {
      updateDisplayedUploadProgressPercent((currentPercent) => currentPercent + 1)
      await sleep(18)
    }

    await sleep(250)
  }

  const resetSelectedFile = () => {
    setSelectedFile(null)
    if (fileInputRef.current) {
      fileInputRef.current.value = ''
    }
  }

  const handleSelectFile = (file) => {
    if (!file || isUploading) return

    // 끌어다 놓기는 input accept를 거치지 않으므로 확장자를 한 번 더 본다(최종 검사는 백엔드)
    if (!hasUploadExtension(file)) {
      resetSelectedFile()
      setMessage('')
      setErrorMessage(`지원하지 않는 파일 형식입니다. ${UPLOAD_FORMAT_LABEL} 파일만 올릴 수 있습니다.`)
      return
    }

    setSelectedFile(file)
    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress(null)
  }

  const handleFileInputChange = (event) => {
    handleSelectFile(event.target.files?.[0] ?? null)
  }

  const handleUploadDragEnter = (event) => {
    event.preventDefault()
    event.stopPropagation()
    if (!isUploading && !isUploadDragActive) {
      setIsUploadDragActive(true)
    }
  }

  const handleUploadDragOver = (event) => {
    event.preventDefault()
    event.stopPropagation()
    if (event.dataTransfer) {
      event.dataTransfer.dropEffect = isUploading ? 'none' : 'copy'
    }
    if (!isUploading && !isUploadDragActive) {
      setIsUploadDragActive(true)
    }
  }

  const handleUploadDragLeave = (event) => {
    event.preventDefault()
    event.stopPropagation()

    const nextTarget = event.relatedTarget
    if (nextTarget instanceof Node && event.currentTarget.contains(nextTarget)) return
    setIsUploadDragActive(false)
  }

  const handleUploadDrop = (event) => {
    event.preventDefault()
    event.stopPropagation()
    setIsUploadDragActive(false)

    if (isUploading) return
    handleSelectFile(event.dataTransfer.files?.[0] ?? null)
  }

  const handleUpload = async (event) => {
    event.preventDefault()
    if (!selectedFile || isUploading) return

    setIsUploading(true)
    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress({ percent: 0, message: '파일 업로드를 준비하고 있습니다.', status: 'processing' })

    try {
      const uploadResult = await uploadDocument(selectedFile, {
        categoryId: selectedUploadCategoryId,
        ...uploadSource,
      })
      resetSelectedFile()
      setUploadSource(EMPTY_UPLOAD_SOURCE)
      if (uploadResult?.processingStatus === 'PROCESSING') {
        const completedDocument = await waitForDocumentProcessing(uploadResult.documentId)
        await finishUploadProgress()
        showUploadComplete(completedDocument)
        startCandidates(uploadResult)
        return
      }

      await loadDashboard({ silent: true })
      await finishUploadProgress()
      showUploadComplete(uploadResult)
      startCandidates(uploadResult)
    } catch (error) {
      setErrorMessage(error.message)
    } finally {
      setIsUploading(false)
    }
  }

  // 검토 모드로 올라간 문서(검토 대기)면 후보(추천) 만들기를 부르고 끝날 때까지 행에 「추천 만드는 중」을 보인다.
  // 검토 모드를 모르는 backend는 응답에 reviewStatus가 없으므로 부르지 않는다
  const startCandidates = async (uploadResult) => {
    const documentId = uploadResult?.documentId
    if (documentId == null || uploadResult?.reviewStatus !== 'PENDING') return

    const setCandidateState = (state) =>
      setCandidateStates((current) => {
        const next = { ...current }
        if (state) next[documentId] = state
        else delete next[documentId]
        return next
      })

    setCandidateState('running')
    try {
      await createReviewCandidates(documentId)
      const startedAt = Date.now()
      while (Date.now() - startedAt < CANDIDATES_TIMEOUT_MS) {
        await sleep(CANDIDATES_POLL_MS)
        const status = (await getDocumentReview(documentId))?.review?.candidatesStatus
        if (status === 'READY') {
          setCandidateState(null)
          return
        }
        if (status === 'FAILED') break
      }
      setCandidateState('failed')
    } catch {
      // 실패 이유는 검토 화면이 보인다(「다시 만들기」). 목록에는 실패만 표시한다
      setCandidateState('failed')
    }
  }

  const handleSyncIndex = async (document) => {
    if (syncingIds.includes(document.id)) return
    setSyncingIds((current) => [...current, document.id])
    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress(null)
    try {
      await syncIndex([document.id])
      setMessage('색인을 DB 값에 맞추고 있어요.')
      await loadDashboard({ silent: true })
    } catch (error) {
      setErrorMessage(error.message)
    } finally {
      setSyncingIds((current) => current.filter((id) => id !== document.id))
    }
  }

  const handleCreateCategory = async (event) => {
    event.preventDefault()
    const trimmedName = categoryName.trim()
    if (!trimmedName) return

    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress(null)

    try {
      await createCategory(trimmedName)
      setCategoryName('')
      setMessage('카테고리를 추가했습니다.')
      await loadDashboard()
    } catch (error) {
      setErrorMessage(error.message)
    }
  }

  const handleConfirmDeleteDocument = async () => {
    if (!deleteTarget || isUploading || isDeleting) return

    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress(null)
    setIsDeleting(true)

    try {
      await deleteDocument(deleteTarget.id)
      setMessage('문서를 삭제했습니다.')
      setDocuments((prevDocuments) => prevDocuments.filter((document) => document.id !== deleteTarget.id))
      setDeleteTarget(null)
    } catch (error) {
      setErrorMessage(error.message)
    } finally {
      setIsDeleting(false)
    }
  }

  const handleOpenDocumentChunks = async (document) => {
    setSelectedDocument(document)
    setDocumentChunks([])
    setChunksErrorMessage('')
    setIsChunksLoading(true)

    try {
      const chunks = await listDocumentChunks(document.id)
      setDocumentChunks(Array.isArray(chunks) ? chunks : [])
    } catch (error) {
      setChunksErrorMessage(error.message)
    } finally {
      setIsChunksLoading(false)
    }
  }

  const handleCloseNotice = () => {
    setMessage('')
    setErrorMessage('')
    setLastUploadSummary(null)
    setUploadProgress(null)
  }

  const handleSavePrompt = async (event) => {
    event.preventDefault()
    const trimmedPrompt = systemPrompt.trim()
    if (!trimmedPrompt || isPromptSaving) return

    setPromptMessage('')
    setPromptErrorMessage('')
    setIsPromptSaving(true)

    try {
      const updatedPromptConfig = await updatePromptConfig(trimmedPrompt)
      setPromptConfig(updatedPromptConfig)
      setSystemPrompt(updatedPromptConfig?.systemPrompt ?? trimmedPrompt)
      setPromptMessage('프롬프트 설정을 저장했습니다.')
    } catch (error) {
      setPromptErrorMessage(error.message)
    } finally {
      setIsPromptSaving(false)
    }
  }

  const handleLogout = async () => {
    setIsLoggingOut(true)

    try {
      await logout()
    } finally {
      navigate('/admin/login')
    }
  }

  return (
    <section className={isRailCollapsed ? 'admin-surface admin-surface--rail-collapsed' : 'admin-surface'}>
      <aside className="admin-rail" aria-label="관리자 메뉴">
        <div className="admin-rail__top">
          <Link className="admin-brand-link" to="/" aria-label="챗봇 홈으로 이동">
            <img className="admin-brand-link__logo" src={inqLogoUrl} alt="InQ" />
            <img className="admin-brand-link__symbol" src={inqSymbolUrl} alt="" />
          </Link>
          <button
            type="button"
            className="admin-rail__toggle"
            aria-label={isRailCollapsed ? '관리자 사이드바 열기' : '관리자 사이드바 닫기'}
            aria-expanded={!isRailCollapsed}
            onClick={() => setIsRailCollapsed((prev) => !prev)}
          >
            <span aria-hidden="true" />
          </button>
        </div>

        <nav className="admin-rail__nav" aria-label="관리자 섹션">
          {menuSections().map((section) => (
            <button
              key={section.id}
              type="button"
              className={activeSection === section.id ? 'admin-rail__item admin-rail__item--active' : 'admin-rail__item'}
              aria-current={activeSection === section.id ? 'page' : undefined}
              onClick={() => goToSection(section.id)}
            >
              {section.label}
            </button>
          ))}
        </nav>

        <div className="admin-rail__bottom">
          <button
            type="button"
            className="admin-rail__logout"
            onClick={handleLogout}
            disabled={isLoggingOut}
          >
            {isLoggingOut ? '로그아웃 중' : '로그아웃'}
          </button>
        </div>
      </aside>

      <main className="admin-main">
        {activeSection === 'dashboard' && (
          <section className="admin-view" aria-labelledby="admin-dashboard-title">
            <header className="admin-hero">
              <div>
                <h1 id="admin-dashboard-title">대시보드</h1>
              </div>
              <button type="button" className="admin-ghost-button" onClick={refreshDashboard} disabled={isLoading}>
                새로고침
              </button>
            </header>

            <section className="admin-todo" aria-labelledby="admin-todo-title">
              <h2 id="admin-todo-title">할 일</h2>
              {pendingCount > 0 && (
                <button type="button" className="admin-todo__row" onClick={openPendingDocuments}>
                  <span>검토 대기 문서</span>
                  <strong>{pendingCount}건</strong>
                  <ChevronIcon />
                </button>
              )}
              {unansweredTotal > 0 && (
                <button type="button" className="admin-todo__row" onClick={() => goToSection('unanswered')}>
                  <span>확인할 질문</span>
                  <strong>{unansweredTotal}개</strong>
                  <ChevronIcon />
                </button>
              )}
              {!isLoading && pendingCount === 0 && !(unansweredTotal > 0) && (
                <p className="admin-todo__empty">지금 할 일이 없어요.</p>
              )}
            </section>

            <section className="admin-metrics" aria-label="시스템 요약">
              <article>
                <span>문서</span>
                <strong>{documents.length}</strong>
              </article>
              <article>
                <span>청크</span>
                <strong>{totalChunks}</strong>
              </article>
              <article>
                <span>카테고리</span>
                <strong>{categories.length}</strong>
              </article>
            </section>

            <section className="feedback-summary" aria-label="답변 피드백 요약">
              <header>
                <div>
                  <span>답변 피드백</span>
                  <strong>{formatPercent(feedbackStats.positiveRate)} 긍정</strong>
                </div>
                <p>총 {feedbackStats.totalCount}건</p>
              </header>
              <div
                className="feedback-summary__bar"
                role="img"
                aria-label={`좋아요 ${feedbackStats.positiveCount}건, 싫어요 ${feedbackStats.negativeCount}건`}
              >
                <span
                  className="feedback-summary__bar-positive"
                  style={{ width: feedbackStats.totalCount > 0 ? formatPercent(feedbackStats.positiveRate) : '0%' }}
                />
                <span
                  className="feedback-summary__bar-negative"
                  style={{ width: feedbackStats.totalCount > 0 ? formatPercent(1 - feedbackStats.positiveRate) : '0%' }}
                />
              </div>
              <div className="feedback-summary__legend">
                <span>
                  <i className="feedback-summary__dot feedback-summary__dot--positive" aria-hidden="true" />
                  좋아요 {feedbackStats.positiveCount}
                </span>
                <span>
                  <i className="feedback-summary__dot feedback-summary__dot--negative" aria-hidden="true" />
                  싫어요 {feedbackStats.negativeCount}
                </span>
              </div>
            </section>
          </section>
        )}

        {activeSection === 'documents' && (
          <div ref={documentsRootRef} className="admin-section-root">
            <DocumentsView
              documents={documents}
              categories={categories}
              isLoading={isLoading}
              loadError={listErrorMessage}
              onRetry={() => loadDashboard()}
              filter={documentFilter}
              onFilterChange={setDocumentFilter}
              query={documentQuery}
              onQueryChange={setDocumentQuery}
              category={selectedCategory}
              onCategoryChange={setSelectedCategory}
              candidateStates={candidateStates}
              canReview={Boolean(findSection('review'))}
              onOpenReview={(document) => goToSection('review', { documentId: document.id })}
              onOpenChunks={handleOpenDocumentChunks}
              onDelete={setDeleteTarget}
              onSyncIndex={handleSyncIndex}
              syncingIds={syncingIds}
              isBusy={isUploading || isDeleting}
              upload={{
                fileInputRef,
                selectedFile,
                categoryId: selectedUploadCategoryId,
                onCategoryIdChange: setSelectedUploadCategoryId,
                source: uploadSource,
                onSourceChange: setUploadSource,
                isUploading,
                isDragActive: isUploadDragActive,
                dragHandlers: {
                  onDragEnter: handleUploadDragEnter,
                  onDragOver: handleUploadDragOver,
                  onDragLeave: handleUploadDragLeave,
                  onDrop: handleUploadDrop,
                },
                onFileChange: handleFileInputChange,
                onSubmit: handleUpload,
              }}
              categoryForm={{
                name: categoryName,
                onNameChange: setCategoryName,
                onSubmit: handleCreateCategory,
              }}
            />
            <FirstVisitGuide
              key="documents"
              screen="documents"
              rootRef={documentsRootRef}
              ready={!isLoading && !isUploading && !listErrorMessage}
            />
          </div>
        )}

        {activeSection === 'prompt' && (
          <section className="admin-view" aria-labelledby="admin-prompt-title">
            <div className="admin-section__header">
              <div>
                <h1 id="admin-prompt-title">답변 정책</h1>
              </div>
            </div>
            <form className="prompt-panel" onSubmit={handleSavePrompt}>
              <label>
                시스템 프롬프트
                <textarea
                  value={systemPrompt}
                  onChange={(event) => {
                    setSystemPrompt(event.target.value)
                    setPromptMessage('')
                    setPromptErrorMessage('')
                  }}
                  disabled={isPromptLoading || isPromptSaving}
                  rows={5}
                />
              </label>
              <div className="prompt-panel__meta">
                <span>마지막 저장: {formatDateTime(promptConfig?.updatedAt)}</span>
                <span>수정 관리자: {promptConfig?.updatedByUsername || '-'}</span>
              </div>
              {promptMessage && <p className="prompt-panel__message">{promptMessage}</p>}
              {promptErrorMessage && (
                <p className="prompt-panel__message prompt-panel__message--error">{promptErrorMessage}</p>
              )}
              <button
                type="submit"
                className="admin-primary-button"
                disabled={isPromptLoading || isPromptSaving || !systemPrompt.trim() || !isPromptDirty}
              >
                {isPromptSaving ? '저장 중' : '저장'}
              </button>
            </form>
          </section>
        )}

        {activeSection === 'unanswered' && <UnansweredQuestions />}

        {LoadedSection && (
          <Suspense fallback={<p className="admin-empty">화면을 불러오는 중이에요.</p>}>
            <LoadedSection key={activeSection} params={sectionParams} onNavigate={goToSection} />
          </Suspense>
        )}
      </main>

      {isUploading && (
        <div className="admin-modal-backdrop" role="presentation">
          <section
            className="admin-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="admin-uploading-title"
          >
            <p>업로드 중</p>
            <h2 id="admin-uploading-title">문서를 처리하고 있습니다</h2>
            <span>{uploadProgress?.message ?? '청킹과 임베딩 색인이 끝나면 결과를 표시합니다.'}</span>
            <div
              className="admin-progress"
              role="progressbar"
              aria-valuemin="0"
              aria-valuemax="100"
              aria-valuenow={displayedUploadProgressPercent}
              aria-label="문서 처리 진행률"
            >
              <span style={{ width: `${displayedUploadProgressPercent}%` }} />
            </div>
            <small className="admin-progress__value">{displayedUploadProgressPercent}%</small>
          </section>
        </div>
      )}

      {!isUploading && (message || errorMessage) && (
        <div className="admin-modal-backdrop" role="presentation">
          <section
            className={errorMessage ? 'admin-modal admin-modal--error' : 'admin-modal'}
            role="dialog"
            aria-modal="true"
            aria-labelledby="admin-notice-title"
          >
            <p>{errorMessage ? '처리할 수 없습니다' : '완료'}</p>
            <h2 id="admin-notice-title">{errorMessage || message}</h2>
            {!errorMessage && lastUploadSummary && (
              <span>
                청크 {lastUploadSummary.chunkCount}개
                {formatDuration(lastUploadSummary.processingDurationMs)
                  ? ` · 처리 시간 ${formatDuration(lastUploadSummary.processingDurationMs)}`
                  : ''}
              </span>
            )}
            <button type="button" className="admin-primary-button" onClick={handleCloseNotice}>
              확인
            </button>
          </section>
        </div>
      )}

      {deleteTarget && (
        <div className="admin-modal-backdrop" role="presentation">
          <section
            className="admin-modal admin-modal--danger"
            role="dialog"
            aria-modal="true"
            aria-labelledby="admin-delete-title"
          >
            <h2 id="admin-delete-title">문서를 삭제할까요?</h2>
            <span>{deleteTarget.originalName}</span>
            {isUploading && <small className="admin-modal__hint">업로드 중에는 삭제할 수 없습니다.</small>}
            <div className="admin-modal__actions">
              <button type="button" className="admin-ghost-button" onClick={() => setDeleteTarget(null)}>
                취소
              </button>
              <button
                type="button"
                className="admin-danger-button"
                onClick={handleConfirmDeleteDocument}
                disabled={isUploading || isDeleting}
              >
                {isDeleting ? '삭제 중' : '삭제'}
              </button>
            </div>
          </section>
        </div>
      )}

      {selectedDocument && (
        <div className="admin-modal-backdrop" role="presentation">
          <section
            className="admin-modal admin-modal--wide"
            role="dialog"
            aria-modal="true"
            aria-labelledby="admin-chunks-title"
          >
            <div className="admin-modal__header">
              <div>
                <h2 id="admin-chunks-title">{selectedDocument.originalName}</h2>
              </div>
              <button type="button" className="admin-text-button" onClick={() => setSelectedDocument(null)}>
                닫기
              </button>
            </div>

            <div className="chunk-list">
              {isChunksLoading ? (
                <p className="admin-empty">청크를 불러오는 중입니다.</p>
              ) : chunksErrorMessage ? (
                <p className="admin-empty">{chunksErrorMessage}</p>
              ) : documentChunks.length > 0 ? (
                documentChunks.map((chunk) => (
                  <article key={chunk.id || chunk.chunkIndex} className="chunk-card">
                    <header>
                      <strong>청크 {chunk.chunkIndex + 1}</strong>
                      <span>{chunk.id}</span>
                    </header>
                    <p>{chunk.content}</p>
                  </article>
                ))
              ) : (
                <p className="admin-empty">저장된 청크가 없습니다.</p>
              )}
            </div>
          </section>
        </div>
      )}
    </section>
  )
}

export default AdminDashboardPage
