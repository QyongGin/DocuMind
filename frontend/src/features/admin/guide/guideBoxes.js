// 안내 테두리 자리 재기. 틀(root) 안의 [data-guide="<id>"] 요소 위치를 틀 기준 좌표로 돌려준다.
// 안내 섹션의 GuideFrame과 처음 안내 덧그림이 함께 쓴다.

export function findGuideElement(root, id) {
  if (!root) return null
  return root.querySelector(`[data-guide="${CSS.escape(id)}"]`)
}

// steps 순서대로 { id, number, top, left, width, height }. 화면에 없는(숨긴) 요소는 뺀다
export function measureGuideBoxes(root, steps) {
  if (!root) return []
  const rootRect = root.getBoundingClientRect()
  const boxes = []
  steps.forEach((step, index) => {
    const element = findGuideElement(root, step.id)
    if (!element) return
    const rect = element.getBoundingClientRect()
    if (rect.width === 0 && rect.height === 0) return
    boxes.push({
      id: step.id,
      number: index + 1,
      top: rect.top - rootRect.top,
      left: rect.left - rootRect.left,
      width: rect.width,
      height: rect.height,
    })
  })
  return boxes
}
