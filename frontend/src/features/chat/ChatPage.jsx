import { Fragment, useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { env } from '../../config/env.js'
import { logout } from '../../services/authApi.js'
import { updateChatFeedback } from '../../services/chatFeedbackApi.js'
import { openChatStream } from '../../services/chatStream.js'
import { getAuthProfile, hasAccessToken } from '../../services/authStorage.js'
import { deleteChatSession, getChatSession, listChatSessions } from '../../services/chatHistoryApi.js'
import { getSessionKey } from '../../utils/sessionKey.js'
import { AnswerEvidence } from './AnswerEvidence.jsx'
import { DevInfoPanel } from './DevInfoPanel.jsx'
import inqLogoUrl from '../../images/inq-logo.png'
import inqSymbolUrl from '../../images/inq-symbol.png'
import './chat.css'

const TOKEN_FLUSH_INTERVAL_MS = 50
const COMPOSER_MIN_HEIGHT = 40
const COMPOSER_MAX_HEIGHT = 136
// 이 폭부터 대화 목록을 화면 옆에 둔다. 더 좁으면 대화 위에 덮어 연다(chat.css의 같은 값과 맞춘다)
const WIDE_LAYOUT_QUERY = '(min-width: 834px)'
// 첫 화면에서 누르면 바로 묻는 예시 질문
const EXAMPLE_QUESTIONS = ['휴학 신청 기간이 언제예요?', '장학금은 어떻게 신청해요?', '등록금 납부 기간을 알려 주세요']

function isWideLayout() {
  return typeof window === 'undefined' ? true : window.matchMedia(WIDE_LAYOUT_QUERY).matches
}

function NewChatIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M12 5v14M5 12h14" />
    </svg>
  )
}

function SidebarIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M5 5.5h14A1.5 1.5 0 0 1 20.5 7v10A1.5 1.5 0 0 1 19 18.5H5A1.5 1.5 0 0 1 3.5 17V7A1.5 1.5 0 0 1 5 5.5Z" />
      <path d="M9 5.5v13" />
    </svg>
  )
}

function SendIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M12 19V5M6 11l6-6 6 6" />
    </svg>
  )
}

function StopIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <rect x="7" y="7" width="10" height="10" rx="1.5" />
    </svg>
  )
}

function DeleteIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M5 7h14" />
      <path d="M10 11v6M14 11v6" />
      <path d="M8 7l.8 12h6.4L16 7" />
      <path d="M9.5 7l.8-2h3.4l.8 2" />
    </svg>
  )
}

function ThumbUpIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M7 10.5v9" />
      <path d="M3.8 10.5h3.2v9H3.8a1.3 1.3 0 0 1-1.3-1.3v-6.4a1.3 1.3 0 0 1 1.3-1.3Z" />
      <path d="M7 10.5 11.7 4a1.7 1.7 0 0 1 3 1.4l-.9 3.2h4.6a2 2 0 0 1 1.9 2.5l-1.6 6a3.3 3.3 0 0 1-3.2 2.4H7" />
    </svg>
  )
}

function ThumbDownIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M7 13.5v-9" />
      <path d="M3.8 13.5h3.2v-9H3.8a1.3 1.3 0 0 0-1.3 1.3v6.4a1.3 1.3 0 0 0 1.3 1.3Z" />
      <path d="M7 13.5 11.7 20a1.7 1.7 0 0 0 3-1.4l-.9-3.2h4.6a2 2 0 0 0 1.9-2.5l-1.6-6a3.3 3.3 0 0 0-3.2-2.4H7" />
    </svg>
  )
}

function SettingsIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M12 15.2a3.2 3.2 0 1 0 0-6.4 3.2 3.2 0 0 0 0 6.4Z" />
      <path d="M19.4 15a1.7 1.7 0 0 0 .34 1.88l.06.06a2.05 2.05 0 0 1-2.9 2.9l-.06-.06a1.7 1.7 0 0 0-1.88-.34 1.7 1.7 0 0 0-1.03 1.56V21a2.05 2.05 0 0 1-4.1 0v-.08A1.7 1.7 0 0 0 8.9 19.4a1.7 1.7 0 0 0-1.88.34l-.06.06a2.05 2.05 0 0 1-2.9-2.9l.06-.06A1.7 1.7 0 0 0 4.46 15 1.7 1.7 0 0 0 2.9 13.97H2.8a2.05 2.05 0 0 1 0-4.1h.08A1.7 1.7 0 0 0 4.44 8.9a1.7 1.7 0 0 0-.34-1.88l-.06-.06a2.05 2.05 0 0 1 2.9-2.9l.06.06A1.7 1.7 0 0 0 8.88 4.46 1.7 1.7 0 0 0 9.91 2.9V2.8a2.05 2.05 0 0 1 4.1 0v.08a1.7 1.7 0 0 0 1.03 1.56 1.7 1.7 0 0 0 1.88-.34l.06-.06a2.05 2.05 0 0 1 2.9 2.9l-.06.06a1.7 1.7 0 0 0-.34 1.88 1.7 1.7 0 0 0 1.56 1.03h.08a2.05 2.05 0 0 1 0 4.1h-.08A1.7 1.7 0 0 0 19.4 15Z" />
    </svg>
  )
}

function LoadingDots() {
  return (
    <span className="loading-dots" aria-hidden="true">
      <span />
      <span />
      <span />
    </span>
  )
}

function ProfileIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" focusable="false">
      <path d="M12 12.5a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z" />
      <path d="M4.8 20a7.2 7.2 0 0 1 14.4 0" />
    </svg>
  )
}

function getRoleLabel(role) {
  if (role === 'ADMIN') return '관리자'
  if (role === 'STAFF') return '교직원'
  return '학생'
}

function getIdentifierLabel(role) {
  if (role === 'ADMIN') return '관리자 번호'
  if (role === 'STAFF') return '교번'
  return '학번'
}

function feedbackFromScore(score) {
  if (Number(score) === 1) return 'positive'
  if (Number(score) === -1) return 'negative'
  return null
}

function scoreFromFeedback(feedback) {
  return feedback === 'positive' ? 1 : -1
}

function renderMarkdownInline(text) {
  return String(text)
    .split(/(\*\*[^*]+\*\*)/g)
    .map((part, index) => {
      if (part.startsWith('**') && part.endsWith('**')) {
        return <strong key={`${part}-${index}`}>{part.slice(2, -2)}</strong>
      }
      return part
    })
}

// 답 글을 서버가 준 링크 자리([start, end), ADR-0050 결정 5)와 나머지로 나눠 링크는 누를 수 있게 그린다.
// 자리가 글과 맞지 않거나 http(s) 주소가 아니면 링크로 그리지 않는다
function renderAnswerWithLinks(text, links = []) {
  const parts = []
  let cursor = 0
  ;[...links]
    .sort((left, right) => left.start - right.start)
    .forEach((link) => {
      const isValid = link.start >= cursor && /^https?:\/\//.test(link.url) && text.slice(link.start, link.end) === link.url
      if (!isValid) return
      parts.push({ text: text.slice(cursor, link.start) })
      parts.push({ link })
      cursor = link.end
    })
  parts.push({ text: text.slice(cursor) })

  return parts.map((part, index) =>
    part.link ? (
      <a key={`link-${index}`} className="answer-link" href={part.link.url} target="_blank" rel="noopener noreferrer">
        {part.link.url}
      </a>
    ) : (
      <Fragment key={`text-${index}`}>{renderAnswerText(part.text)}</Fragment>
    )
  )
}

function renderAnswerText(text) {
  return String(text)
    .split('\n')
    .map((line, index, lines) => (
      <span key={`${line}-${index}`}>
        {renderMarkdownInline(line)}
        {index < lines.length - 1 && <br />}
      </span>
    ))
}

function ChatPage() {
  const eventSourceRef = useRef(null)
  const transcriptRef = useRef(null)
  const profileMenuRef = useRef(null)
  const deleteModalRef = useRef(null)
  const previousFocusRef = useRef(null)
  const pendingTokenRef = useRef('')
  const tokenFlushTimerRef = useRef(null)
  const [isLoggedIn, setIsLoggedIn] = useState(() => hasAccessToken())
  const [isProfileOpen, setIsProfileOpen] = useState(false)
  const [isSidebarOpen, setIsSidebarOpen] = useState(isWideLayout)
  const [question, setQuestion] = useState('')
  const [submittedQuestion, setSubmittedQuestion] = useState('')
  const [messageId, setMessageId] = useState(null)
  const [answer, setAnswer] = useState('')
  // 화면용 답의 참고한 문서와 거절 안내(ADR-0050). 검색 후보는 관리자 개발자 정보(DevInfoPanel)가 관리자 API로 받는다
  const [references, setReferences] = useState([])
  const [guidance, setGuidance] = useState(null)
  // 답 속 링크와 그 자리. 흐르는 동안은 비어 있고 답이 끝나면 서버가 준다
  const [links, setLinks] = useState([])
  // 답이 가리킨 근거에 든 표의 원본. 답이 끝나면 서버가 준다
  const [tables, setTables] = useState([])
  const [isStreaming, setIsStreaming] = useState(false)
  const [errorMessage, setErrorMessage] = useState('')
  const [feedback, setFeedback] = useState(null)
  const [isFeedbackSaving, setIsFeedbackSaving] = useState(false)
  const [feedbackError, setFeedbackError] = useState('')
  const [historySessions, setHistorySessions] = useState([])
  const [isHistoryLoading, setIsHistoryLoading] = useState(false)
  const [historyError, setHistoryError] = useState('')
  const [deleteTarget, setDeleteTarget] = useState(null)
  const authProfile = isLoggedIn ? getAuthProfile() : null

  const refreshLoginState = () => {
    const nextIsLoggedIn = hasAccessToken()
    if (nextIsLoggedIn !== isLoggedIn) {
      setIsLoggedIn(nextIsLoggedIn)
      if (!nextIsLoggedIn) {
        setIsProfileOpen(false)
        setHistorySessions([])
      }
    }
    return nextIsLoggedIn
  }

  const clearTokenFlushTimer = () => {
    if (tokenFlushTimerRef.current === null) return

    window.clearTimeout(tokenFlushTimerRef.current)
    tokenFlushTimerRef.current = null
  }

  const flushBufferedAnswerTokens = () => {
    clearTokenFlushTimer()

    const bufferedTokens = pendingTokenRef.current
    if (!bufferedTokens) return

    pendingTokenRef.current = ''
    setAnswer((prevAnswer) => prevAnswer + bufferedTokens)
  }

  const resetBufferedAnswerTokens = () => {
    clearTokenFlushTimer()
    pendingTokenRef.current = ''
  }

  const appendAnswerToken = (token) => {
    pendingTokenRef.current += token

    if (tokenFlushTimerRef.current !== null) return

    tokenFlushTimerRef.current = window.setTimeout(() => {
      tokenFlushTimerRef.current = null
      flushBufferedAnswerTokens()
    }, TOKEN_FLUSH_INTERVAL_MS)
  }

  useEffect(() => {
    return () => {
      eventSourceRef.current?.close()
      if (tokenFlushTimerRef.current !== null) {
        window.clearTimeout(tokenFlushTimerRef.current)
      }
    }
  }, [])

  useEffect(() => {
    transcriptRef.current?.scrollTo({
      top: transcriptRef.current.scrollHeight,
      behavior: 'smooth',
    })
  }, [answer, errorMessage])

  useEffect(() => {
    if (isLoggedIn) {
      loadHistory()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isLoggedIn])

  useEffect(() => {
    if (question) return

    document
      .querySelectorAll('.chat-composer textarea')
      .forEach((textarea) => {
        textarea.style.height = `${COMPOSER_MIN_HEIGHT}px`
      })
  }, [question])

  const loadHistory = async () => {
    const shouldUseAuth = refreshLoginState()
    setIsHistoryLoading(true)
    setHistoryError('')

    try {
      const sessions = await listChatSessions({
        auth: shouldUseAuth,
        sessionKey: getSessionKey(),
      })
      setHistorySessions(Array.isArray(sessions) ? sessions : [])
    } catch (error) {
      setHistoryError(error.message)
    } finally {
      setIsHistoryLoading(false)
    }
  }

  const openHistorySession = async (sessionId) => {
    if (!sessionId || isStreaming) return

    closeSidebarOnNarrow()
    const shouldUseAuth = refreshLoginState()
    resetBufferedAnswerTokens()
    setErrorMessage('')
    setFeedback(null)
    setFeedbackError('')

    try {
      const detail = await getChatSession(sessionId, {
        auth: shouldUseAuth,
        sessionKey: getSessionKey(),
      })
      const messages = Array.isArray(detail?.messages) ? detail.messages : []
      const lastMessage = [...messages].reverse().find((message) => message.question || message.answer)
      if (!lastMessage) return

      setSubmittedQuestion(lastMessage.question ?? detail.title ?? '')
      setMessageId(lastMessage.messageId ?? null)
      setAnswer(lastMessage.answer ?? '')
      setReferences(Array.isArray(lastMessage.references) ? lastMessage.references : [])
      setGuidance(lastMessage.guidance ?? null)
      setLinks(Array.isArray(lastMessage.links) ? lastMessage.links : [])
      setTables(Array.isArray(lastMessage.tables) ? lastMessage.tables : [])
      setFeedback(feedbackFromScore(lastMessage.feedbackScore))
    } catch (error) {
      setHistoryError(error.message)
    }
  }

  const requestHistoryDelete = (session) => {
    if (!session?.sessionId || isStreaming) return

    setDeleteTarget(session)
  }

  const cancelHistoryDelete = () => {
    setDeleteTarget(null)
  }

  useEffect(() => {
    if (!isProfileOpen) return

    const handlePointerDown = (event) => {
      if (!profileMenuRef.current?.contains(event.target)) {
        setIsProfileOpen(false)
      }
    }

    const handleKeyDown = (event) => {
      if (event.key === 'Escape') {
        setIsProfileOpen(false)
      }
    }

    document.addEventListener('mousedown', handlePointerDown)
    document.addEventListener('keydown', handleKeyDown)

    return () => {
      document.removeEventListener('mousedown', handlePointerDown)
      document.removeEventListener('keydown', handleKeyDown)
    }
  }, [isProfileOpen])

  useEffect(() => {
    if (!deleteTarget) return

    previousFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null

    window.setTimeout(() => {
      const firstButton = deleteModalRef.current?.querySelector('button')
      ;(firstButton ?? deleteModalRef.current)?.focus()
    }, 0)

    const handleKeyDown = (event) => {
      if (event.key === 'Escape') {
        cancelHistoryDelete()
      }
    }

    document.addEventListener('keydown', handleKeyDown)

    return () => {
      document.removeEventListener('keydown', handleKeyDown)
      previousFocusRef.current?.focus()
      previousFocusRef.current = null
    }
  }, [deleteTarget])

  const confirmHistoryDelete = async () => {
    if (!deleteTarget?.sessionId || isStreaming) return

    const shouldUseAuth = refreshLoginState()
    try {
      await deleteChatSession(deleteTarget.sessionId, {
        auth: shouldUseAuth,
        sessionKey: getSessionKey(),
      })
      setHistorySessions((prevSessions) =>
        prevSessions.filter((session) => session.sessionId !== deleteTarget.sessionId)
      )
      setDeleteTarget(null)
    } catch (error) {
      setHistoryError(error.message)
    }
  }

  // 좁은 화면에서는 대화 목록이 대화를 덮으므로 고른 뒤 닫는다
  const closeSidebarOnNarrow = () => {
    if (!isWideLayout()) setIsSidebarOpen(false)
  }

  const startStream = (event) => {
    event.preventDefault()
    submitQuestion(question)
  }

  // 입력창, 예시 질문, 오류 뒤 「다시 질문」이 함께 쓴다
  const submitQuestion = (text) => {
    const trimmedQuestion = text.trim()
    if (!trimmedQuestion || isStreaming) {
      return
    }

    eventSourceRef.current?.close()
    resetBufferedAnswerTokens()
    const sessionKey = getSessionKey()
    const shouldUseAuth = refreshLoginState()
    setSubmittedQuestion(trimmedQuestion)
    setMessageId(null)
    setQuestion('')
    setAnswer('')
    setReferences([])
    setGuidance(null)
    setLinks([])
    setTables([])
    setErrorMessage('')
    setFeedback(null)
    setFeedbackError('')
    setIsStreaming(true)

    eventSourceRef.current = openChatStream({
      question: trimmedQuestion,
      auth: shouldUseAuth,
      sessionKey,
      topK: env.defaultTopK,
      onToken: appendAnswerToken,
      onDone: ({
        answer: completedAnswer,
        messageId: completedMessageId,
        references: nextReferences,
        guidance: nextGuidance,
        links: nextLinks,
        tables: nextTables,
      }) => {
        flushBufferedAnswerTokens()
        if (completedAnswer) {
          setAnswer(completedAnswer)
        }
        setMessageId(completedMessageId ?? null)
        setReferences(nextReferences)
        setGuidance(nextGuidance)
        setLinks(nextLinks)
        setTables(nextTables)
        setIsStreaming(false)
        loadHistory()
      },
      onError: (message) => {
        flushBufferedAnswerTokens()
        setErrorMessage(message)
        setIsStreaming(false)
      },
    })
  }

  const stopStream = () => {
    eventSourceRef.current?.close()
    flushBufferedAnswerTokens()
    setIsStreaming(false)
  }

  const handleFeedback = async (nextFeedback) => {
    if (!messageId || isFeedbackSaving || feedback === nextFeedback) return

    const shouldUseAuth = refreshLoginState()
    setFeedbackError('')
    setIsFeedbackSaving(true)

    try {
      const response = await updateChatFeedback(messageId, scoreFromFeedback(nextFeedback), {
        auth: shouldUseAuth,
        sessionKey: getSessionKey(),
      })
      setFeedback(feedbackFromScore(response?.score) ?? nextFeedback)
    } catch (error) {
      setFeedbackError(error.message)
    } finally {
      setIsFeedbackSaving(false)
    }
  }

  const resizeComposer = (target) => {
    target.style.height = `${COMPOSER_MIN_HEIGHT}px`
    target.style.height = `${Math.min(target.scrollHeight, COMPOSER_MAX_HEIGHT)}px`
  }

  const handleQuestionChange = (event) => {
    setQuestion(event.target.value)
    resizeComposer(event.target)
  }

  const handleComposerKeyDown = (event) => {
    if (event.key !== 'Enter' || event.shiftKey) return

    event.preventDefault()
    event.currentTarget.form?.requestSubmit()
  }

  const canSend = question.trim().length > 0 && !isStreaming
  const hasConversation = submittedQuestion || answer || errorMessage
  const canGiveFeedback = Boolean(answer) && Boolean(messageId) && !isStreaming && !errorMessage && !isFeedbackSaving
  const isAdmin = authProfile?.role === 'ADMIN'

  const resetChat = () => {
    eventSourceRef.current?.close()
    resetBufferedAnswerTokens()
    setQuestion('')
    setSubmittedQuestion('')
    setMessageId(null)
    setAnswer('')
    setReferences([])
    setGuidance(null)
    setLinks([])
    setTables([])
    setErrorMessage('')
    setFeedback(null)
    setFeedbackError('')
    setIsStreaming(false)
    setIsProfileOpen(false)
    setDeleteTarget(null)
    closeSidebarOnNarrow()
  }

  const handleLogout = async () => {
    try {
      await logout()
    } finally {
      eventSourceRef.current?.close()
      resetBufferedAnswerTokens()
      setIsLoggedIn(false)
      setIsSidebarOpen(false)
      setIsProfileOpen(false)
      setHistorySessions([])
      setHistoryError('')
      setSubmittedQuestion('')
      setMessageId(null)
      setAnswer('')
      setReferences([])
      setGuidance(null)
      setLinks([])
    setTables([])
      setFeedback(null)
      setFeedbackError('')
      setErrorMessage('')
      setIsStreaming(false)
    }
  }

  const renderHistoryContent = () => {
    if (isHistoryLoading) {
      return <p className="history-state">불러오는 중</p>
    }

    if (historyError) {
      return <p className="history-state history-state--error">{historyError}</p>
    }

    if (historySessions.length > 0) {
      return historySessions.map((session) => (
        <div key={session.sessionId} className="history-entry">
          <button
            type="button"
            className="history-card"
            onClick={() => openHistorySession(session.sessionId)}
            disabled={isStreaming}
          >
            {session.title || '새 대화'}
          </button>
          <button
            type="button"
            className="history-delete"
            onClick={() => requestHistoryDelete(session)}
            disabled={isStreaming}
            aria-label={`${session.title || '대화'} 삭제`}
            title="삭제"
          >
            <DeleteIcon />
          </button>
        </div>
      ))
    }

    return <p className="history-state">아직 질문이 없어요.</p>
  }

  const renderComposer = (home = false) => (
    <form className={home ? 'chat-composer chat-composer--home' : 'chat-composer'} onSubmit={startStream}>
      <label className="sr-only" htmlFor={home ? 'chat-question-home' : 'chat-question'}>질문 입력</label>
      <textarea
        id={home ? 'chat-question-home' : 'chat-question'}
        value={question}
        onChange={handleQuestionChange}
        onKeyDown={handleComposerKeyDown}
        placeholder="질문을 입력하세요"
        rows={1}
        disabled={isStreaming}
      />
      {isStreaming ? (
        <button type="button" className="composer-icon-button composer-icon-button--stop" onClick={stopStream} aria-label="답변 중단" title="답변 중단">
          <StopIcon />
        </button>
      ) : (
        <button type="submit" className="composer-icon-button" disabled={!canSend} aria-label="질문 보내기" title="질문 보내기">
          <SendIcon />
        </button>
      )}
    </form>
  )

  return (
    <section
      className={[
        'chat-shell',
        isLoggedIn ? 'chat-shell--logged-in' : 'chat-shell--guest',
        isLoggedIn && isSidebarOpen ? 'chat-shell--sidebar-open' : '',
      ].filter(Boolean).join(' ')}
    >
      {isLoggedIn && (
        <aside className="chat-sidebar" aria-label="대화 목록">
          <div className="chat-sidebar__brand">
            <button type="button" className="sidebar-brand-button" onClick={resetChat} aria-label="챗봇 홈">
              <img src={inqLogoUrl} alt="InQ" />
            </button>
            <button
              type="button"
              className="sidebar-toggle"
              onClick={() => setIsSidebarOpen(false)}
              aria-label="대화 목록 닫기"
              title="대화 목록 닫기"
            >
              <SidebarIcon />
            </button>
          </div>

          <button type="button" className="new-chat-button" onClick={resetChat}>
            <NewChatIcon />
            새 질문
          </button>

          <div className="sidebar-section">
            <h2>최근 질문</h2>
            <div className="history-list">
              {renderHistoryContent()}
            </div>
          </div>

          {isAdmin && (
            <Link className="admin-home-link" to="/admin">
              <SettingsIcon />
              관리자 화면
            </Link>
          )}
        </aside>
      )}
      {isLoggedIn && isSidebarOpen && (
        <button
          type="button"
          className="sidebar-scrim"
          onClick={() => setIsSidebarOpen(false)}
          aria-label="대화 목록 닫기"
        />
      )}

      <section className="chat-main">
        <header className="chat-topbar">
          {isLoggedIn ? (
            !isSidebarOpen && (
              <button
                type="button"
                className="sidebar-toggle"
                onClick={() => setIsSidebarOpen(true)}
                aria-label="대화 목록 열기"
                title="대화 목록 열기"
              >
                <SidebarIcon />
              </button>
            )
          ) : (
            <Link className="chat-brand" to="/" onClick={resetChat} aria-label="챗봇 홈">
              <img src={inqLogoUrl} alt="InQ" />
            </Link>
          )}
          {isLoggedIn ? (
            <div className="profile-menu" ref={profileMenuRef}>
              <button
                type="button"
                className="chat-topbar__auth"
                onClick={() => setIsProfileOpen((prev) => !prev)}
                aria-label="프로필"
                aria-expanded={isProfileOpen}
              >
                <ProfileIcon />
              </button>
              {isProfileOpen && (
                <section className="profile-popover" aria-label="사용자 정보">
                  <header>
                    <span>{getRoleLabel(authProfile?.role)}</span>
                    <strong>{authProfile?.username || '-'}</strong>
                  </header>
                  <dl>
                    <div>
                      <dt>{getIdentifierLabel(authProfile?.role)}</dt>
                      <dd>{authProfile?.id ?? '-'}</dd>
                    </div>
                    <div>
                      <dt>계정</dt>
                      <dd>{authProfile?.username || '-'}</dd>
                    </div>
                  </dl>
                  <button type="button" className="profile-logout" onClick={handleLogout}>
                    로그아웃
                  </button>
                </section>
              )}
            </div>
          ) : (
            <Link className="chat-topbar__login" to="/admin/login">
              로그인
            </Link>
          )}
        </header>

        <div ref={transcriptRef} className="chat-canvas" aria-live="polite">
          <div className="conversation-stack">
            {hasConversation ? (
              <>
                {submittedQuestion && (
                  <article className="chat-row chat-row--user">
                    <div className="user-bubble">{submittedQuestion}</div>
                  </article>
                )}

                <div className="assistant-cluster">
                  <article className="answer-card">
                    <div className="answer-card__header">
                      <img src={inqSymbolUrl} alt="" />
                      <strong>인하공전 AI 답변</strong>
                    </div>
                    {answer ? (
                      <p>
                        {renderAnswerWithLinks(answer, isStreaming ? [] : links)}
                        {isStreaming && <span className="typing-caret" aria-hidden="true" />}
                      </p>
                    ) : isStreaming ? (
                      <p className="answer-loading">
                        학교 안내 문서를 찾고 답변을 작성하고 있습니다
                        <LoadingDots />
                      </p>
                    ) : (
                      !errorMessage && <p className="answer-stopped">답변을 멈췄어요.</p>
                    )}
                    {errorMessage && (
                      <div className="answer-error">
                        <p>{errorMessage}</p>
                        {submittedQuestion && (
                          <button type="button" className="answer-retry" onClick={() => submitQuestion(submittedQuestion)}>
                            다시 질문
                          </button>
                        )}
                      </div>
                    )}
                  </article>
                </div>

                <AnswerEvidence
                  key={`evidence-${messageId}`}
                  messageId={messageId}
                  tables={tables}
                  guidance={guidance}
                  references={references}
                  getRequestOptions={() => ({ auth: refreshLoginState(), sessionKey: getSessionKey() })}
                />

                {isAdmin && messageId && !isStreaming && <DevInfoPanel key={messageId} messageId={messageId} />}

                {answer && messageId && !isStreaming && !errorMessage && (
                <div className="feedback-bar" role="group" aria-label="답변 피드백">
                  <button
                    type="button"
                    className={
                      feedback === 'positive'
                        ? 'icon-action icon-action--positive icon-action--selected'
                        : 'icon-action icon-action--positive'
                    }
                    onClick={() => handleFeedback('positive')}
                    disabled={!canGiveFeedback}
                    aria-pressed={feedback === 'positive'}
                    aria-label="좋아요"
                    title="좋아요"
                  >
                    <ThumbUpIcon />
                  </button>
                  <button
                    type="button"
                    className={
                      feedback === 'negative'
                        ? 'icon-action icon-action--negative icon-action--selected'
                        : 'icon-action icon-action--negative'
                    }
                    onClick={() => handleFeedback('negative')}
                    disabled={!canGiveFeedback}
                    aria-pressed={feedback === 'negative'}
                    aria-label="싫어요"
                    title="싫어요"
                  >
                    <ThumbDownIcon />
                  </button>
                  {(isFeedbackSaving || feedbackError) && (
                    <span className={feedbackError ? 'feedback-status feedback-status--error' : 'feedback-status'}>
                      {feedbackError || '저장 중'}
                    </span>
                  )}
                </div>
                )}
              </>
            ) : (
              <div className="chat-welcome">
                <h1>무엇을 도와드릴까요?</h1>
                <p>입학, 학사, 장학, 휴학과 복학 안내를 학교 문서에서 찾아 답변합니다.</p>
                {renderComposer(true)}
                <ul className="example-questions" aria-label="예시 질문">
                  {EXAMPLE_QUESTIONS.map((example) => (
                    <li key={example}>
                      <button type="button" className="example-question" onClick={() => submitQuestion(example)}>
                        {example}
                      </button>
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        </div>

        {hasConversation && renderComposer()}
      </section>

      {deleteTarget && (
        <div
          className="chat-modal-backdrop"
          role="presentation"
          onMouseDown={(event) => {
            if (event.target === event.currentTarget) {
              cancelHistoryDelete()
            }
          }}
        >
          <section
            ref={deleteModalRef}
            className="chat-confirm-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="delete-history-title"
            tabIndex={-1}
          >
            <h2 id="delete-history-title">질문 기록을 삭제할까요?</h2>
            <p>삭제한 질문 기록은 다시 불러올 수 없습니다.</p>
            <div className="chat-confirm-modal__actions">
              <button type="button" className="chat-modal-secondary" onClick={cancelHistoryDelete}>
                취소
              </button>
              <button type="button" className="chat-modal-danger" onClick={confirmHistoryDelete} disabled={isStreaming}>
                삭제
              </button>
            </div>
          </section>
        </div>
      )}
    </section>
  )
}

export default ChatPage
