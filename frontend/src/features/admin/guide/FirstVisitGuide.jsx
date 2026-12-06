// 처음 안내 덧그림(명세 9-6절): 화면을 처음 열 때 한 번, 실제 화면의 [data-guide] 자리에 빨간 테두리를 덮고
// 한 번에 한 번호씩 설명을 보인다. 닫으면 localStorage에 기억해 다시 뜨지 않는다. 다시 보기는 「안내」 섹션.
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { findGuideElement } from './guideBoxes.js'
import { hasSeenGuide, markGuideSeen } from './guideStorage.js'
import { guideStepsFor } from './guideSteps.js'
import './admin-guide.css'

function GuideOverlay({ screen, steps, root, onClose }) {
  const [index, setIndex] = useState(0)
  const [rect, setRect] = useState(null)
  const nextButtonRef = useRef(null)
  const step = steps[index]
  const isLast = index === steps.length - 1

  const measure = useCallback(() => {
    const element = findGuideElement(root, step.id)
    if (!element) {
      setRect(null)
      return
    }
    const box = element.getBoundingClientRect()
    setRect({ top: box.top, left: box.left, width: box.width, height: box.height })
  }, [root, step.id])

  useLayoutEffect(() => {
    findGuideElement(root, step.id)?.scrollIntoView({ block: 'center' })
    // 스크롤이 끝난 다음 그림에서 잰다
    const frameId = window.requestAnimationFrame(measure)
    window.addEventListener('resize', measure)
    window.addEventListener('scroll', measure, true)
    return () => {
      window.cancelAnimationFrame(frameId)
      window.removeEventListener('resize', measure)
      window.removeEventListener('scroll', measure, true)
    }
  }, [root, step.id, measure])

  useEffect(() => {
    nextButtonRef.current?.focus()
  }, [index])

  useEffect(() => {
    const handleKeyDown = (event) => {
      if (event.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [onClose])

  return (
    <div className="guide-overlay" role="presentation">
      {rect && (
        <div
          className="guide-box guide-box--active guide-box--fixed"
          style={{ top: rect.top, left: rect.left, width: rect.width, height: rect.height }}
          aria-hidden="true"
        >
          <span className="guide-box__number">{index + 1}</span>
        </div>
      )}
      <section
        className="guide-bubble"
        role="dialog"
        aria-modal="true"
        aria-labelledby={`guide-bubble-title-${screen}`}
      >
        <p className="guide-bubble__count">{index + 1} / {steps.length}</p>
        <h2 id={`guide-bubble-title-${screen}`}>{step.title}</h2>
        <p>{step.body}</p>
        <div className="guide-bubble__actions">
          <button type="button" className="guide-button" onClick={onClose}>
            건너뛰기
          </button>
          <button
            ref={nextButtonRef}
            type="button"
            className="guide-button guide-button--primary"
            onClick={() => (isLast ? onClose() : setIndex((current) => current + 1))}
          >
            {isLast ? '알겠어요' : '다음'}
          </button>
        </div>
      </section>
    </div>
  )
}

// screen: guideSteps.js 열쇠, rootRef: 실제 화면을 감싼 요소, ready: 화면 데이터가 다 그려졌는지
export function FirstVisitGuide({ screen, rootRef, ready }) {
  const [seen, setSeen] = useState(() => hasSeenGuide(screen))
  const [root, setRoot] = useState(null)
  const allSteps = guideStepsFor(screen)

  // 데이터가 다 그려진 뒤에 화면에 있는 번호만 고른다(예: 검토 대기 0이면 doc-1은 없다)
  useEffect(() => {
    if (!ready || seen) return
    setRoot(rootRef.current)
  }, [ready, seen, rootRef])

  const steps = useMemo(
    () => (root ? allSteps.filter((step) => findGuideElement(root, step.id)) : []),
    [root, allSteps],
  )

  const close = useCallback(() => {
    markGuideSeen(screen)
    setSeen(true)
  }, [screen])

  if (seen || !ready || steps.length === 0) return null
  return (
    <GuideOverlay
      screen={screen}
      steps={steps}
      root={root}
      onClose={close}
    />
  )
}
