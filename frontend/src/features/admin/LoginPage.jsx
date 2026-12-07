import { useId, useState } from 'react'
import { Link, Navigate, useNavigate } from 'react-router-dom'
import { login } from '../../services/authApi.js'
import { hasAccessToken } from '../../services/authStorage.js'
import inqLogoUrl from '../../images/inq-logo.png'
import './login.css'

// 로그인 유형. 학번 로그인은 학교 포털 연동 전이라 안내만 보인다
const LOGIN_TYPES = [
  { id: 'admin', label: '관리자', identifierLabel: '아이디' },
  { id: 'student', label: '학번', identifierLabel: '학번' },
]

function LoginPage() {
  const navigate = useNavigate()
  const identifierId = useId()
  const passwordId = useId()
  const messageId = useId()
  const [loginType, setLoginType] = useState('admin')
  const [studentId, setStudentId] = useState('')
  const [studentPassword, setStudentPassword] = useState('')
  const [adminUsername, setAdminUsername] = useState('')
  const [adminPassword, setAdminPassword] = useState('')
  const [errorMessage, setErrorMessage] = useState('')
  const [noticeMessage, setNoticeMessage] = useState('')
  const [isSubmitting, setIsSubmitting] = useState(false)

  if (hasAccessToken()) {
    return <Navigate to="/admin" replace />
  }

  const isStudent = loginType === 'student'
  const activeType = LOGIN_TYPES.find((type) => type.id === loginType)

  const switchLoginType = (nextType) => {
    setLoginType(nextType)
    setErrorMessage('')
    setNoticeMessage('')
  }

  const handleSubmit = async (event) => {
    event.preventDefault()
    setErrorMessage('')
    setNoticeMessage('')

    if (isStudent) {
      setNoticeMessage('학번 로그인은 학교 포털과 연결한 뒤에 쓸 수 있어요.')
      return
    }

    setIsSubmitting(true)
    try {
      await login({ username: adminUsername, password: adminPassword })
      navigate('/admin')
    } catch (error) {
      setErrorMessage(error.message)
    } finally {
      setIsSubmitting(false)
    }
  }

  const canSubmit = isStudent ? studentId.trim() && studentPassword : adminUsername.trim() && adminPassword
  const message = errorMessage || noticeMessage

  return (
    <section className="login-page">
      <main className="login-box">
        <Link className="login-brand" to="/" aria-label="챗봇 홈으로 이동">
          <img src={inqLogoUrl} alt="InQ" />
        </Link>
        <h1>로그인</h1>

        <div className="login-types" role="tablist" aria-label="로그인 유형">
          {LOGIN_TYPES.map((type) => (
            <button
              key={type.id}
              type="button"
              role="tab"
              aria-selected={loginType === type.id}
              className={loginType === type.id ? 'login-type login-type--active' : 'login-type'}
              onClick={() => switchLoginType(type.id)}
            >
              {type.label}
            </button>
          ))}
        </div>

        <form className="login-form" onSubmit={handleSubmit} aria-describedby={message ? messageId : undefined}>
          <label htmlFor={identifierId}>{activeType.identifierLabel}</label>
          <input
            id={identifierId}
            value={isStudent ? studentId : adminUsername}
            onChange={(event) => (isStudent ? setStudentId(event.target.value) : setAdminUsername(event.target.value))}
            autoComplete="username"
            autoCapitalize="none"
            spellCheck={false}
            disabled={isSubmitting}
          />
          <label htmlFor={passwordId}>비밀번호</label>
          <input
            id={passwordId}
            type="password"
            value={isStudent ? studentPassword : adminPassword}
            onChange={(event) =>
              isStudent ? setStudentPassword(event.target.value) : setAdminPassword(event.target.value)
            }
            autoComplete="current-password"
            disabled={isSubmitting}
          />

          {message && (
            <p
              id={messageId}
              className={errorMessage ? 'login-message login-message--error' : 'login-message'}
              role={errorMessage ? 'alert' : 'status'}
            >
              {message}
            </p>
          )}

          <button type="submit" className="login-submit" disabled={!canSubmit || isSubmitting}>
            {isSubmitting ? '확인 중' : '로그인'}
          </button>
        </form>

        <p className="login-hint">챗봇은 로그인 없이 쓸 수 있어요.</p>
        <Link className="login-back" to="/">
          챗봇으로 돌아가기
        </Link>
      </main>
    </section>
  )
}

export default LoginPage
