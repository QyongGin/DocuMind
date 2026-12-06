import assert from 'node:assert/strict'
import test from 'node:test'

// 개발용 모의 응답의 모양이 backend 응답(record 칸과 enum)과 같은지 본다.
// 칸 목록은 backend의 응답 record에서 옮겼고, 같은 목록으로 backend 실제 응답 예시(가나대학 데이터)도 검사해
// 목록 자체가 backend와 맞는지 함께 확인한다. 데이터는 지어낸 학교(가나대학)다.

// adminMock.js는 브라우저 타이머를 쓴다
globalThis.window ??= globalThis
const { mockAdminResponse } = await import('./adminMock.js')

// { 칸: 하위 모양 | null }. optional은 backend가 null이면 빼는 칸(@JsonInclude NON_NULL)
const shape = (fields, optional = []) => ({ fields, optional })

const PREVIEW_TABLE = shape({ documentId: null, tableNumber: null, title: null, years: null }, ['reason'])
const PREVIEW = shape({
  tablesBefore: null, tablesAfter: null, gained: PREVIEW_TABLE, lost: PREVIEW_TABLE, unchanged: null,
  groups: shape({ groupKey: null, documentsBefore: null, documentsAfter: null }),
  warnings: shape({ code: null, message: null }, ['groupKey', 'academicYear', 'documentId']),
})
const GROUP_LIST = shape({
  total: null,
  groups: shape({
    groupKey: null, documentCount: null, years: null,
    multiDocYears: shape({ academicYear: null, documentCount: null, primaryDocumentId: null }),
    missingYearCount: null, pendingCount: null,
  }),
})
const GROUP_DETAIL = shape({
  groupKey: null,
  documents: shape({
    documentId: null, originalName: null, academicYear: null, yearPrimary: null, reviewStatus: null,
    searchExcluded: null, postedAt: null, tableCount: null, lastChangeStatus: null,
  }),
  years: shape({ academicYear: null, documentIds: null, primaryDocumentId: null, multi: null }),
  tabs: shape({ tablesWithTabs: null, tablesWithoutTabs: null, reasons: null }),
})
const CHANGE_FIELDS = {
  id: null, kind: null, status: null, method: null, error: null, revertsChangeId: null, createdAt: null,
  finishedAt: null, createdBy: null, revertible: null, revertBlockedReason: null, preview: null, notesLedgerMissing: null,
}
const CHANGE = shape({
  ...CHANGE_FIELDS,
  items: shape({ documentId: null, field: null, before: null, after: null, indexStatus: null }),
})
const CHANGE_LIST = shape({ changes: shape(CHANGE_FIELDS), total: null, page: null, size: null })
const CHANGE_STARTED = shape({ changeId: null, status: null, method: null })
const CHECK = shape({
  checkId: null, scope: null, target: null, status: null, startedAt: null, finishedAt: null, progress: null,
  items: shape({ item: null, level: null, count: null, rows: null }, ['summary', 'reason']),
})
const REVIEW_SCREEN = shape({ document: null, current: null, review: null, tables: null, tablesError: null, editable: null })

// backend enum(DocumentChange, EditionFinder.Reason, ChangePreview.WarningCode, CheckResponse.Level, CheckItem)
const ENUMS = {
  status: ['APPLYING', 'APPLIED', 'FAILED', 'MISMATCH', 'REVERTED'],
  method: ['METADATA', 'REINDEX', 'MIXED', 'DB_ONLY'],
  kind: ['REVIEW', 'MOVE', 'MERGE', 'SPLIT', 'PRIMARY', 'YEAR', 'REVERT', 'INDEX_SYNC', 'IMPORT'],
  tabReason: ['NO_GROUP', 'YEAR_MISSING', 'REVIEW_PENDING', 'NO_OTHER_YEAR', 'NO_MATCH', 'MULTI_MATCH_IN_YEAR'],
  warning: ['MULTI_MATCH_IN_YEAR', 'YEAR_MISSING', 'GROUP_EMPTIED'],
  revertBlocked: ['KIND_NOT_REVERTIBLE', 'APPLYING', 'ALREADY_REVERTED', 'FAILED', 'MISMATCH', 'NOT_LATEST'],
  checkStatus: ['RUNNING', 'DONE', 'FAILED'],
  level: ['OK', 'WARN', 'SKIPPED'],
  checkItem: ['SAME_YEAR_MULTI', 'YEAR_MISSING', 'TAB_TABLES', 'NOTES_MISSING', 'NOTES_CHANGED', 'WEAK_MEMBERS',
    'INDEX_MISMATCH', 'DUPLICATE_CONTENT'],
}

function assertShape(value, spec, path = '응답') {
  if (Array.isArray(value)) {
    value.forEach((item, index) => assertShape(item, spec, `${path}[${index}]`))
    return
  }
  assert.ok(value && typeof value === 'object', `${path}: 객체가 아니다`)
  const allowed = new Set([...Object.keys(spec.fields), ...spec.optional])
  Object.keys(spec.fields).forEach((key) => assert.ok(key in value, `${path}.${key} 칸이 없다`))
  Object.keys(value).forEach((key) => assert.ok(allowed.has(key), `${path}.${key}는 backend에 없는 칸이다`))
  Object.entries(spec.fields).forEach(([key, child]) => {
    if (child && value[key] != null) assertShape(value[key], child, `${path}.${key}`)
  })
}

const oneOf = (value, list, label) => assert.ok(value == null || list.includes(value), `${label}: ${value}`)

function assertPreviewEnums(preview) {
  preview.lost.forEach((table) => oneOf(table.reason, ENUMS.tabReason, 'lost.reason'))
  preview.warnings.forEach((warning) => oneOf(warning.code, ENUMS.warning, 'warnings.code'))
}

function assertChangeEnums(change) {
  oneOf(change.status, ENUMS.status, 'status')
  oneOf(change.method, ENUMS.method, 'method')
  oneOf(change.kind, ENUMS.kind, 'kind')
  oneOf(change.revertBlockedReason, ENUMS.revertBlocked, 'revertBlockedReason')
  assert.equal(change.revertible, change.revertBlockedReason == null, `기록 ${change.id}: revertible과 까닭이 어긋난다`)
}

// backend 결과 노트의 실제 응답 예시(#369, #371, #359). 칸 목록이 backend와 맞는지 확인하는 기준이다
const BACKEND = {
  groupList: {
    total: 1,
    groups: [{ groupKey: '가나대학 학사일정', documentCount: 4, years: [2025, 2026],
      multiDocYears: [{ academicYear: 2026, documentCount: 2, primaryDocumentId: 21 }], missingYearCount: 1, pendingCount: 0 }],
  },
  groupDetail: {
    groupKey: '가나대학 학사일정',
    documents: [{ documentId: 14, originalName: '가나대학 문서', academicYear: 2025, yearPrimary: false, reviewStatus: null,
      searchExcluded: false, postedAt: '2026-12-06', tableCount: 2, lastChangeStatus: 'MISMATCH' }],
    years: [{ academicYear: 2026, documentIds: [12, 13], primaryDocumentId: null, multi: true }],
    tabs: { tablesWithTabs: 4, tablesWithoutTabs: 2, reasons: { MULTI_MATCH_IN_YEAR: 2 } },
  },
  preview: {
    tablesBefore: 4, tablesAfter: 4,
    gained: [{ documentId: 17, tableNumber: 1, title: '학사일정', years: [2026, 2025] }],
    lost: [{ documentId: 15, tableNumber: 1, title: '학사일정', years: [2026, 2025], reason: 'MULTI_MATCH_IN_YEAR' }],
    unchanged: 2,
    groups: [{ groupKey: '가나대학 학사일정', documentsBefore: 2, documentsAfter: 3 }],
    warnings: [{ code: 'MULTI_MATCH_IN_YEAR', groupKey: '가나대학 학사일정', academicYear: 2025,
      message: '2025학년도에 문서가 둘 이상이라 표 2개가 탭에서 빠져요. 대표 문서를 고르세요.' }],
  },
  change: {
    id: 2, kind: 'YEAR', status: 'APPLIED', method: 'METADATA', error: null, revertsChangeId: null,
    createdAt: '2026-12-06T20:29:35', finishedAt: '2026-12-06T20:29:36', createdBy: 'admin',
    revertible: false, revertBlockedReason: 'NOT_LATEST',
    preview: { tablesBefore: 0, tablesAfter: 0, gained: [], lost: [], unchanged: 0, groups: [], warnings: [] },
    items: [{ documentId: 11, field: 'ACADEMIC_YEAR', before: '2026', after: '2025', indexStatus: 'DONE' }],
    notesLedgerMissing: {},
  },
  check: {
    checkId: 2, scope: 'GROUP', target: '가나대학 학사일정', status: 'DONE',
    startedAt: '2026-12-06T20:29:35.942054', finishedAt: '2026-12-06T20:29:35.996092', progress: null,
    items: [
      { item: 'TAB_TABLES', level: 'WARN', count: 1,
        rows: [{ documentId: 6, tableNumber: 1, title: '학사일정', editions: 0, reason: 'NO_YEAR' }],
        summary: { withTabs: 6, withoutTabs: 4 } },
      { item: 'WEAK_MEMBERS', level: 'SKIPPED', count: 0, rows: [],
        reason: '전체 범위에서는 약한 구성원을 세지 않아요. 묶음 범위로 검사해 주세요.' },
    ],
  },
}

test('칸 목록이 backend 실제 응답 예시와 맞다', () => {
  assertShape(BACKEND.groupList, GROUP_LIST)
  assertShape(BACKEND.groupDetail, GROUP_DETAIL)
  assertShape(BACKEND.preview, PREVIEW)
  assertShape(BACKEND.change, CHANGE)
  assertShape(BACKEND.check, CHECK)
})

test('모의: 묶음 목록과 묶음 하나', async () => {
  const list = await mockAdminResponse('/admin/document-groups?q=&page=0&size=50')
  assertShape(list, GROUP_LIST)
  const detail = await mockAdminResponse(`/admin/document-groups/detail?groupKey=${encodeURIComponent('가나대학 학사일정')}`)
  assertShape(detail, GROUP_DETAIL)
  Object.keys(detail.tabs.reasons).forEach((code) => oneOf(code, ENUMS.tabReason, 'tabs.reasons'))
  assert.ok(detail.years.length > 0, '해마다 문서(years)가 있다')
})

test('모의: 묶음 작업 미리 보기는 사라진 표 까닭과 문서마다 YEAR_MISSING을 준다', async () => {
  // 2026 대표(620)를 다른 묶음으로 옮기면 2026이 621 하나가 되고, 학년도 빈 600은 그대로 남는다
  const preview = await mockAdminResponse('/admin/document-groups/changes/preview', {
    method: 'POST', body: { type: 'MOVE', documentIds: [620], toGroupKey: '가나대학 학사일정 공지' },
  })
  assertShape(preview, PREVIEW)
  assertPreviewEnums(preview)
  // 사라지는 표에는 backend처럼 까닭이 늘 붙는다(얻는 표에는 없다)
  assert.ok(preview.lost.length > 0 && preview.lost.every((table) => table.reason), '사라지는 표의 까닭')
  assert.ok(preview.gained.every((table) => !('reason' in table)))
  const yearMissing = preview.warnings.filter((warning) => warning.code === 'YEAR_MISSING')
  assert.ok(yearMissing.length > 0 && yearMissing.every((warning) => warning.documentId != null && warning.message))
  // 문서 하나뿐인 새 묶음은 원래 둘 이상이 아니었으므로 GROUP_EMPTIED가 아니다
  assert.ok(!preview.warnings.some((warning) => warning.code === 'GROUP_EMPTIED' && warning.groupKey === '가나대학 학사일정 공지'))
})

test('모의: 반영, 기록, 최근 반영 목록, 되돌리기, 색인 맞추기', async () => {
  const started = await mockAdminResponse('/admin/document-groups/changes', {
    method: 'POST', body: { type: 'YEAR', documentId: 600, academicYear: 2024 },
  })
  assertShape(started, CHANGE_STARTED)
  let change = await mockAdminResponse(`/admin/changes/${started.changeId}`)
  while (change.status === 'APPLYING') {
    assertChangeEnums(change)
    change = await mockAdminResponse(`/admin/changes/${started.changeId}`)
  }
  assertShape(change, CHANGE)
  assertChangeEnums(change)
  assertShape(change.preview, PREVIEW)

  const list = await mockAdminResponse(`/admin/changes?groupKey=${encodeURIComponent('가나대학 학사일정')}&page=0&size=5`)
  assertShape(list, CHANGE_LIST)
  list.changes.forEach(assertChangeEnums)
  assert.ok(list.changes.some((entry) => entry.kind === 'IMPORT' && entry.revertBlockedReason === 'KIND_NOT_REVERTIBLE'))

  const reverted = await mockAdminResponse(`/admin/changes/${started.changeId}/revert`, { method: 'POST' })
  assertShape(reverted, shape({ changeId: null, status: null, revertsChangeId: null }))
  const after = await mockAdminResponse(`/admin/changes/${started.changeId}`)
  assert.equal(after.revertBlockedReason, 'ALREADY_REVERTED')

  const synced = await mockAdminResponse('/admin/index-sync', { method: 'POST', body: { documentIds: [621] } })
  assertShape(synced, CHANGE_STARTED)
})

test('모의: 검사는 범위를 따르고 전체 범위의 약한 구성원은 SKIPPED', async () => {
  const started = await mockAdminResponse('/admin/checks', { method: 'POST', body: { scope: 'ALL', groupKey: null, documentId: null, items: [] } })
  assertShape(started, shape({ checkId: null, status: null }))
  const running = await mockAdminResponse(`/admin/checks/${started.checkId}`)
  assertShape(running, CHECK)
  const done = await mockAdminResponse(`/admin/checks/${started.checkId}`)
  assertShape(done, CHECK)
  oneOf(done.status, ENUMS.checkStatus, 'check.status')
  assert.equal(done.target, null)
  done.items.forEach((item) => {
    oneOf(item.item, ENUMS.checkItem, 'item')
    oneOf(item.level, ENUMS.level, 'level')
  })
  // 색인 어긋남의 고침은 색인 맞추기나 주석 대장 넣기
  const mismatch = done.items.find((item) => item.item === 'INDEX_MISMATCH')
  mismatch.rows.forEach((row) => oneOf(row.fix, ['INDEX_SYNC', 'NOTES_IMPORT'], 'fix'))
  assert.equal(mismatch.count, mismatch.rows.length)
  assert.ok(mismatch.rows.some((row) => row.field === 'NOTES_REVIEWED' && row.fix === 'NOTES_IMPORT'))
  const weak = done.items.find((item) => item.item === 'WEAK_MEMBERS')
  assert.equal(weak.level, 'SKIPPED')
  assert.ok(weak.reason)

  const one = await mockAdminResponse('/admin/checks', { method: 'POST', body: { scope: 'DOCUMENT', documentId: 912, groupKey: null, items: ['TAB_TABLES'] } })
  await mockAdminResponse(`/admin/checks/${one.checkId}`)
  const doc = await mockAdminResponse(`/admin/checks/${one.checkId}`)
  assert.equal(doc.target, '912')
  assert.deepEqual(doc.items.map((item) => item.item), ['TAB_TABLES'])
})

test('모의: 검토 저장 응답은 검토 화면 전체이고 판 번호가 오른다', async () => {
  const screen = await mockAdminResponse('/admin/documents/912/review')
  assertShape(screen, REVIEW_SCREEN)
  const saved = await mockAdminResponse('/admin/documents/912/review', {
    method: 'PUT', body: { draftVersion: screen.review.draftVersion, decision: 'DRAFT' },
  })
  assertShape(saved, REVIEW_SCREEN)
  assert.equal(saved.review.draftVersion, screen.review.draftVersion + 1)
  const preview = await mockAdminResponse('/admin/documents/912/review/preview', { method: 'POST' })
  assertShape(preview, PREVIEW)
  assertPreviewEnums(preview)
})

test('안내 탭 예시 데이터도 backend 모양이다', async () => {
  const samples = await import('../features/admin/guide/guideSamples.js')
  assertShape(samples.SAMPLE_GROUPS, GROUP_LIST.fields.groups)
  assertShape(samples.SAMPLE_GROUP_DETAIL, GROUP_DETAIL)
  assertShape(samples.SAMPLE_GROUP_CHANGES, shape(CHANGE_FIELDS))
  samples.SAMPLE_GROUP_CHANGES.forEach(assertChangeEnums)
  assertShape(samples.SAMPLE_PREVIEW, PREVIEW)
  assertPreviewEnums(samples.SAMPLE_PREVIEW)
  assertShape(samples.SAMPLE_CHECK_RUN.result, CHECK)
})
