import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { GUIDE_SCREENS, GUIDE_STEPS } from './guideSteps.js'

test('안내 화면마다 번호 설명 목록이 있다', () => {
  GUIDE_SCREENS.forEach((screen) => assert.ok(Array.isArray(GUIDE_STEPS[screen.id]), screen.id))
})

test('문서 관리 번호 설명의 id가 모두 화면 컴포넌트의 data-guide에 있다', () => {
  const source = [
    readFileSync(new URL('../documents/DocumentsView.jsx', import.meta.url), 'utf8'),
    readFileSync(new URL('../documents/UploadPanel.jsx', import.meta.url), 'utf8'),
  ].join('\n')
  GUIDE_STEPS.documents.forEach((step) => {
    assert.match(source, new RegExp(`data-guide(=|={[^}]*)["']${step.id}["']`), step.id)
  })
})

test('검토 번호 설명의 id가 모두 검토 화면 컴포넌트의 data-guide에 있다', () => {
  const source = ['ReviewView.jsx', 'GroupYearTab.jsx', 'ChecksTab.jsx']
    .map((name) => readFileSync(new URL(`../review/${name}`, import.meta.url), 'utf8'))
    .join('\n')
  assert.ok(GUIDE_STEPS.review.length > 0)
  GUIDE_STEPS.review.forEach((step) => {
    assert.match(source, new RegExp(`data-guide(=|={[^}]*)["']${step.id}["']`), step.id)
  })
})

test('표 주석 번호 설명의 id가 모두 표 주석 컴포넌트의 data-guide에 있다', () => {
  const source = ['NotesTab.jsx', 'NoteTable.jsx']
    .map((name) => readFileSync(new URL(`../review/${name}`, import.meta.url), 'utf8'))
    .join('\n')
  assert.ok(GUIDE_STEPS.notes.length > 0)
  GUIDE_STEPS.notes.forEach((step) => {
    assert.match(source, new RegExp(`data-guide(=|={[^}]*)["']${step.id}["']`), step.id)
  })
})
