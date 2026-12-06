import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { GUIDE_FLOW, GUIDE_SCREENS, GUIDE_STEPS } from './guideSteps.js'

// 안내 화면마다 그 화면을 그리는 컴포넌트 파일(명세 12절 F4 줄: 번호 id가 실제 컴포넌트의 data-guide에 있어야 한다)
const SCREEN_SOURCES = {
  documents: ['../documents/DocumentsView.jsx', '../documents/UploadPanel.jsx'],
  review: ['../review/ReviewView.jsx', '../review/GroupYearTab.jsx'],
  notes: ['../review/NotesTab.jsx', '../review/NoteTable.jsx'],
  checks: ['../review/ChecksTab.jsx'],
  groups: ['../groups/GroupsView.jsx'],
  preview: ['../preview/PreviewSheet.jsx'],
}

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8')

test('안내 화면은 여섯이고 화면마다 컴포넌트 파일이 정해져 있다', () => {
  assert.deepEqual(GUIDE_SCREENS.map((screen) => screen.id), Object.keys(SCREEN_SOURCES))
})

test('화면마다 번호 설명의 id가 모두 그 화면 컴포넌트의 data-guide에 있다', () => {
  GUIDE_SCREENS.forEach((screen) => {
    const steps = GUIDE_STEPS[screen.id]
    assert.ok(steps?.length > 0, `${screen.id} 번호 설명이 비었다`)
    const source = SCREEN_SOURCES[screen.id].map(read).join('\n')
    steps.forEach((step) => {
      assert.match(source, new RegExp(`data-guide(=|={[^}]*)["']${step.id}["']`), `${screen.id}: ${step.id}`)
    })
  })
})

test('번호 id는 화면을 통틀어 겹치지 않고, 제목과 설명이 있다', () => {
  const ids = GUIDE_SCREENS.flatMap((screen) => GUIDE_STEPS[screen.id].map((step) => step.id))
  assert.equal(new Set(ids).size, ids.length)
  GUIDE_SCREENS.forEach((screen) => GUIDE_STEPS[screen.id].forEach((step) => {
    assert.ok(step.title && step.body, step.id)
  }))
})

test('화면마다 안내 그림(guidePreviews)이 한 줄씩 있다', () => {
  const source = read('./guidePreviews.jsx')
  GUIDE_SCREENS.forEach((screen) => {
    assert.match(source, new RegExp(`^\\s+${screen.id}: \\(\\) =>`, 'm'), screen.id)
  })
})

test('맨 위 다섯 단계는 올리기부터 검사까지 순서대로 안내 화면으로 간다', () => {
  assert.deepEqual(GUIDE_FLOW.map((step) => step.screen), ['documents', 'review', 'notes', 'preview', 'checks'])
  const screens = new Set(GUIDE_SCREENS.map((screen) => screen.id))
  GUIDE_FLOW.forEach((step) => {
    assert.ok(screens.has(step.screen), step.screen)
    assert.ok(step.title && step.body, step.screen)
  })
})
