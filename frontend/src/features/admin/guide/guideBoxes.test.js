import assert from 'node:assert/strict'
import test from 'node:test'
import { isGuideTargetShown, measureGuideBoxes, shownGuideSteps } from './guideBoxes.js'

// node에는 DOM이 없어 querySelector와 getBoundingClientRect만 흉내 낸다
globalThis.CSS ??= { escape: (value) => value }

const rect = (top, left, width, height) => ({ top, left, width, height })
const element = (box) => ({ getBoundingClientRect: () => box })

// 묶음 관리 첫 방문: 같은 해 여럿이 없어 grpm-1이 없고, 좁은 화면에서 묶음을 열어 목록(grpm-2, 3)이 display: none
function fakeRoot(elements) {
  return {
    getBoundingClientRect: () => rect(0, 0, 375, 800),
    querySelector: (selector) => elements[selector.match(/data-guide="(.+)"/)[1]] ?? null,
  }
}

const steps = ['grpm-1', 'grpm-2', 'grpm-3', 'grpm-4'].map((id) => ({ id, title: id, body: id }))
const root = fakeRoot({
  'grpm-2': element(rect(0, 0, 0, 0)),
  'grpm-3': element(rect(0, 0, 0, 0)),
  'grpm-4': element(rect(120, 16, 340, 200)),
})

test('대상이 없거나 크기 0(숨김)인 번호는 처음 안내에서 건너뛴다', () => {
  assert.equal(isGuideTargetShown(null), false)
  assert.equal(isGuideTargetShown(element(rect(0, 0, 0, 0))), false)
  assert.equal(isGuideTargetShown(element(rect(10, 10, 100, 0))), true)
  assert.deepEqual(shownGuideSteps(root, steps).map((step) => step.id), ['grpm-4'])
})

test('남은 번호가 없으면 빈 목록(덧그림을 띄우지 않음)', () => {
  assert.deepEqual(shownGuideSteps(fakeRoot({ 'grpm-2': element(rect(0, 0, 0, 0)) }), steps), [])
  assert.deepEqual(shownGuideSteps(null, steps), [])
})

test('안내 틀도 숨은 대상에는 테두리를 그리지 않고, 번호는 설명 목록 순서 그대로', () => {
  assert.deepEqual(measureGuideBoxes(root, steps), [
    { id: 'grpm-4', number: 4, top: 120, left: 16, width: 340, height: 200 },
  ])
})
