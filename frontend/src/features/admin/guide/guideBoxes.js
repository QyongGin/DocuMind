// 안내 테두리 자리 재기. 틀(root) 안의 [data-guide="<id>"] 요소 위치를 틀 기준 좌표로 돌려준다.
// 안내 섹션의 GuideFrame과 처음 안내 덧그림이 함께 쓴다.

export function findGuideElement(root, id) {
  if (!root) return null
  return root.querySelector(`[data-guide="${CSS.escape(id)}"]`)
}

// 대상이 그려져 있는지. display: none인 곳(좁은 화면에서 접힌 목록 등)은 요소가 있어도 크기가 0이다
export function isGuideTargetShown(element) {
  if (!element) return false
  const rect = element.getBoundingClientRect()
  return rect.width > 0 || rect.height > 0
}

// 화면에 보이는 번호만. 처음 안내 덧그림이 이것으로 건너뛸 번호를 고른다
export function shownGuideSteps(root, steps) {
  if (!root) return []
  return steps.filter((step) => isGuideTargetShown(findGuideElement(root, step.id)))
}

// steps 순서대로 { id, number, top, left, width, height }. 화면에 없는(숨긴) 요소는 뺀다
export function measureGuideBoxes(root, steps) {
  if (!root) return []
  const rootRect = root.getBoundingClientRect()
  const boxes = []
  steps.forEach((step, index) => {
    const element = findGuideElement(root, step.id)
    if (!isGuideTargetShown(element)) return
    const rect = element.getBoundingClientRect()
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
