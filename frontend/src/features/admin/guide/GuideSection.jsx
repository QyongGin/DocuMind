// 「안내」 섹션(명세 9-5절): 맨 위 다섯 단계(올리기 → 추천 → 고치기 → 반영 → 검사)와 그 밖의 화면 칩 →
// 실제 컴포넌트를 예시 데이터로 그린 틀 → 번호 설명 목록.
// 번호 설명을 누르면 그 테두리로 스크롤하고 테두리를 굵게 한다.
import { useState } from 'react'
import { GuideFrame } from './GuideFrame.jsx'
import { GUIDE_PREVIEWS } from './guidePreviews.jsx'
import { GUIDE_FLOW, GUIDE_SCREENS, guideStepsFor } from './guideSteps.js'
import './admin-guide.css'

export default function GuideSection({ params = {}, onNavigate }) {
  const screen = GUIDE_SCREENS.some((item) => item.id === params.screen) ? params.screen : GUIDE_SCREENS[0].id
  const [activeId, setActiveId] = useState(null)
  const steps = guideStepsFor(screen)
  const renderPreview = GUIDE_PREVIEWS[screen]
  const ready = Boolean(renderPreview) && steps.length > 0
  const screenLabel = GUIDE_SCREENS.find((item) => item.id === screen)?.label ?? ''
  // 다섯 단계에 없는 화면(묶음 관리)은 칩으로 연다
  const otherScreens = GUIDE_SCREENS.filter((item) => !GUIDE_FLOW.some((step) => step.screen === item.id))

  const selectScreen = (id) => {
    setActiveId(null)
    onNavigate?.('guide', { screen: id })
  }

  const selectStep = (id) => {
    setActiveId(id)
    document.querySelector(`[data-guide-box="${CSS.escape(id)}"]`)?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }

  return (
    <section className="admin-view admin-guide" aria-labelledby="admin-guide-title">
      <div className="admin-section__header">
        <div>
          <p>Guide</p>
          <h1 id="admin-guide-title">안내</h1>
        </div>
      </div>

      <ol className="guide-flow" aria-label="처음 하는 순서">
        {GUIDE_FLOW.map((step, index) => (
          <li key={step.screen}>
            <button
              type="button"
              className={step.screen === screen ? 'guide-flow__step guide-flow__step--active' : 'guide-flow__step'}
              aria-current={step.screen === screen ? 'step' : undefined}
              onClick={() => selectScreen(step.screen)}
            >
              <span className="guide-flow__number" aria-hidden="true">{index + 1}</span>
              <span className="guide-flow__text">
                <strong>{step.title}</strong>
                <span>{step.body}</span>
              </span>
            </button>
          </li>
        ))}
      </ol>

      <div className="guide-screens" role="group" aria-label="그 밖의 화면">
        <span className="guide-screens__label">그 밖에</span>
        {otherScreens.map((item) => (
          <button
            key={item.id}
            type="button"
            className={item.id === screen ? 'guide-chip guide-chip--active' : 'guide-chip'}
            aria-pressed={item.id === screen}
            onClick={() => selectScreen(item.id)}
          >
            {item.label}
          </button>
        ))}
      </div>

      <h2 className="guide-screen-title">{screenLabel}</h2>

      {ready ? (
        <>
          <GuideFrame steps={steps} activeId={activeId}>
            {renderPreview()}
          </GuideFrame>
          <ol className="guide-steps">
            {steps.map((step, index) => (
              <li key={step.id}>
                <button
                  type="button"
                  className={step.id === activeId ? 'guide-step guide-step--active' : 'guide-step'}
                  onClick={() => selectStep(step.id)}
                >
                  <span className="guide-step__number" aria-hidden="true">{index + 1}</span>
                  <span className="guide-step__text">
                    <strong>{step.title}</strong>
                    <span>{step.body}</span>
                  </span>
                </button>
              </li>
            ))}
          </ol>
        </>
      ) : (
        <p className="guide-empty">이 화면 안내는 준비 중이에요.</p>
      )}
    </section>
  )
}
