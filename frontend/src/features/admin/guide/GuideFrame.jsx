// 안내 틀(명세 9-5절): 실제 화면 컴포넌트를 예시 데이터로 그리고, 그 안의 [data-guide] 자리에
// 빨간 테두리와 번호를 덮어 그린다. 캡처 이미지가 아니라서 화면 컴포넌트가 바뀌면 안내도 따라 바뀐다.
// 안의 화면은 inert라 누르거나 초점을 줄 수 없다.
import { useLayoutEffect, useRef, useState } from 'react'
import { measureGuideBoxes } from './guideBoxes.js'
import './admin-guide.css'

function sameBoxes(a, b) {
  if (a.length !== b.length) return false
  return a.every((box, index) => {
    const other = b[index]
    return box.id === other.id && box.top === other.top && box.left === other.left
      && box.width === other.width && box.height === other.height
  })
}

export function GuideFrame({ steps, activeId = null, children }) {
  const rootRef = useRef(null)
  const screenRef = useRef(null)
  const [boxes, setBoxes] = useState([])

  useLayoutEffect(() => {
    const root = rootRef.current
    if (!root) return undefined

    const measure = () => {
      const next = measureGuideBoxes(root, steps)
      setBoxes((current) => (sameBoxes(current, next) ? current : next))
    }
    measure()

    // 틀 폭이 바뀌거나(창 크기, 메뉴 접기) 안의 화면이 다시 그려지면 다시 잰다
    const resizeObserver = new ResizeObserver(measure)
    resizeObserver.observe(root)
    if (screenRef.current) resizeObserver.observe(screenRef.current)
    const mutationObserver = new MutationObserver(measure)
    if (screenRef.current) mutationObserver.observe(screenRef.current, { childList: true, subtree: true })

    return () => {
      resizeObserver.disconnect()
      mutationObserver.disconnect()
    }
  }, [steps])

  return (
    <div className="guide-frame" ref={rootRef}>
      <div className="guide-frame__screen" ref={screenRef} inert>
        {children}
      </div>
      {boxes.map((box) => (
        <div
          key={box.id}
          className={box.id === activeId ? 'guide-box guide-box--active' : 'guide-box'}
          data-guide-box={box.id}
          style={{ top: box.top, left: box.left, width: box.width, height: box.height }}
          aria-hidden="true"
        >
          <span className="guide-box__number">{box.number}</span>
        </div>
      ))}
    </div>
  )
}
