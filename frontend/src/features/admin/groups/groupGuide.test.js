import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { GUIDE_STEPS } from '../guide/guideSteps.js'

test('묶음 관리 번호 설명의 id가 모두 화면 컴포넌트의 data-guide에 있다', () => {
  const source = readFileSync(new URL('./GroupsView.jsx', import.meta.url), 'utf8')
  assert.equal(GUIDE_STEPS.groups.length, 6)
  GUIDE_STEPS.groups.forEach((step) => {
    assert.match(source, new RegExp(`data-guide=["']${step.id}["']`), step.id)
  })
})
