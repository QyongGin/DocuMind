import assert from 'node:assert/strict'
import test from 'node:test'
import { ADMIN_SECTIONS, buildSectionQuery, menuSections, readSectionQuery } from './adminSections.js'

test('메뉴: 묶음은 문서 바로 다음, 안내는 맨 끝', () => {
  const labels = menuSections().map((section) => section.label)
  assert.equal(labels[labels.indexOf('문서') + 1], '묶음')
  assert.equal(labels.at(-1), '안내')
})

test('섹션 id는 겹치지 않고 load가 있으면 함수다', () => {
  const ids = ADMIN_SECTIONS.map((section) => section.id)
  assert.equal(new Set(ids).size, ids.length)
  ADMIN_SECTIONS.filter((section) => 'load' in section).forEach((section) => {
    assert.equal(typeof section.load, 'function', section.id)
  })
})

test('주소 쿼리를 섹션과 값으로 읽는다', () => {
  assert.deepEqual(readSectionQuery('?section=groups&groupKey=가나대학 학사일정'), {
    sectionId: 'groups',
    params: { groupKey: '가나대학 학사일정' },
  })
  assert.deepEqual(readSectionQuery('?section=guide&screen=documents'), {
    sectionId: 'guide',
    params: { screen: 'documents' },
  })
})

test('쿼리가 없거나 모르는 섹션이면 대시보드, 섹션에 없는 값은 버린다', () => {
  assert.deepEqual(readSectionQuery(''), { sectionId: 'dashboard', params: {} })
  assert.deepEqual(readSectionQuery('?section=없는화면&documentId=912'), { sectionId: 'dashboard', params: {} })
  assert.deepEqual(readSectionQuery('?section=documents&documentId=912'), { sectionId: 'documents', params: {} })
})

test('섹션과 값을 주소 쿼리로 만들고 다시 읽으면 같다', () => {
  assert.equal(buildSectionQuery('dashboard'), '')
  assert.equal(buildSectionQuery('documents'), '?section=documents')
  const query = buildSectionQuery('groups', { groupKey: '가나대학 학사/일정', 모르는값: 1 })
  assert.equal(query, '?section=groups&groupKey=%EA%B0%80%EB%82%98%EB%8C%80%ED%95%99+%ED%95%99%EC%82%AC%2F%EC%9D%BC%EC%A0%95')
  assert.deepEqual(readSectionQuery(query), { sectionId: 'groups', params: { groupKey: '가나대학 학사/일정' } })
})

test('빈 값은 쿼리에 남기지 않는다', () => {
  assert.equal(buildSectionQuery('guide', { screen: '' }), '?section=guide')
  assert.equal(buildSectionQuery('guide', { screen: null }), '?section=guide')
})
