// 개발용 모의 응답. VITE_ADMIN_MOCK=true로 띄운 개발 서버에서만 불린다(adminRequest.js).
// backend 관리자 문서 검토 API가 붙기 전에 화면을 보려고 둔다. 값은 지어낸 가나대학 데이터이고
// 모양은 관리자 문서 등록 기능 명세 6절 응답 예시와 같다.

const documents = [
  {
    id: 912, originalName: '가나대학_2026학년도_장학금_안내.pdf', categoryName: '장학', academicYear: 2026,
    fileSize: 184233, chunkCount: 14, processingStatus: 'READY', reviewStatus: 'PENDING', groupKey: null,
    searchExcluded: true, yearPrimary: false, hasStoredFile: true, notesLedger: 'NONE', notesLedgerMissing: null,
    lastChangeStatus: null, createdAt: '2026-12-06T14:20:11',
  },
  {
    id: 913, originalName: '가나대학_2026학년도_기숙사_입사_안내.hwp', categoryName: '생활', academicYear: 2026,
    fileSize: 92011, chunkCount: 9, processingStatus: 'READY', reviewStatus: 'PENDING', groupKey: null,
    searchExcluded: true, yearPrimary: false, hasStoredFile: true, notesLedger: 'NONE', notesLedgerMissing: null,
    lastChangeStatus: null, createdAt: '2026-12-06T15:02:40',
  },
  {
    id: 620, originalName: '가나대학_2026_학사일정.pdf', categoryName: '학사', academicYear: 2026,
    fileSize: 210554, chunkCount: 22, processingStatus: 'READY', reviewStatus: 'APPROVED', groupKey: '가나대학 학사일정',
    searchExcluded: false, yearPrimary: true, hasStoredFile: true, notesLedger: 'REVIEWED', notesLedgerMissing: 0,
    lastChangeStatus: 'APPLIED', createdAt: '2026-01-05T09:12:00',
  },
  {
    id: 621, originalName: '2026 학사일정 공지', categoryName: '학사', academicYear: 2026,
    fileSize: 40210, chunkCount: 6, processingStatus: 'READY', reviewStatus: null, groupKey: '가나대학 학사일정',
    searchExcluded: false, yearPrimary: false, hasStoredFile: false, notesLedger: 'NONE', notesLedgerMissing: null,
    lastChangeStatus: 'MISMATCH', createdAt: '2026-01-05T09:20:00',
  },
  {
    id: 590, originalName: '가나대학_2025_학사일정.pdf', categoryName: '학사', academicYear: 2025,
    fileSize: 198002, chunkCount: 20, processingStatus: 'READY', reviewStatus: null, groupKey: '가나대학 학사일정',
    searchExcluded: true, yearPrimary: false, hasStoredFile: false, notesLedger: 'REVIEWED', notesLedgerMissing: 0,
    lastChangeStatus: null, createdAt: '2025-01-07T10:00:00',
  },
  {
    id: 512, originalName: '가나대학_2025학년도_장학금_안내.pdf', categoryName: '장학', academicYear: 2025,
    fileSize: 176400, chunkCount: 13, processingStatus: 'READY', reviewStatus: null, groupKey: '가나대학 장학금 안내',
    searchExcluded: false, yearPrimary: false, hasStoredFile: false, notesLedger: 'REVIEWED', notesLedgerMissing: 0,
    lastChangeStatus: null, createdAt: '2025-02-12T11:30:00',
  },
  {
    id: 488, originalName: '가나대학_동아리_모집_공고.docx', categoryName: null, academicYear: null,
    fileSize: 30500, chunkCount: 3, processingStatus: 'READY', reviewStatus: 'REJECTED', groupKey: null,
    searchExcluded: true, yearPrimary: false, hasStoredFile: true, notesLedger: 'NONE', notesLedgerMissing: null,
    lastChangeStatus: null, createdAt: '2026-11-20T16:45:00',
  },
]

const preview = {
  tablesBefore: 4, tablesAfter: 6,
  gained: [{ documentId: 620, tableNumber: 1, title: '학사일정', years: [2026, 2025] }],
  lost: [], unchanged: 4,
  groups: [{ groupKey: '가나대학 학사일정', documentsBefore: 3, documentsAfter: 3 }],
  warnings: [{
    code: 'MULTI_MATCH_IN_YEAR', groupKey: '가나대학 학사일정', academicYear: 2026,
    message: '2026학년도에 문서가 둘이라 표 2개가 탭에서 빠져요. 대표 문서를 고르세요.',
  }],
}

// 검토 초안 판 번호(PUT이 하나씩 올린다)
const draftVersions = new Map()

function review(documentId) {
  const document = documents.find((item) => item.id === documentId) ?? documents[0]
  return {
    document: {
      id: document.id, originalName: document.originalName, reviewStatus: document.reviewStatus,
      processingStatus: document.processingStatus, hasStoredFile: document.hasStoredFile,
      searchExcluded: document.searchExcluded, originTitle: '2026학년도 장학금 안내', sourcePostedAt: '2026-02-10',
    },
    current: { groupKey: document.groupKey, academicYear: document.academicYear, yearPrimary: document.yearPrimary,
      searchExcluded: document.searchExcluded, notesLedger: null },
    review: {
      id: 77, state: 'OPEN', decision: null, method: 'RULE', draftVersion: draftVersions.get(documentId) ?? 3,
      candidatesStatus: 'READY', candidatesError: null,
      candidates: {
        group: [{
          groupKey: '가나대학 장학금 안내', documentCount: 3, years: [2023, 2024, 2025],
          members: [{
            documentId: 512, title: '2025학년도 장학금 안내', academicYear: 2025, postedAt: '2025-02-12',
            groupKey: '가나대학 장학금 안내', edition: true, renamed: false,
            signals: { title: true, header: true, body: true, boardFormat: true },
            evidence: {
              title: '장학금안내',
              header: { matched_tables: 1, tables_a: 1, tables_b: 1, best: 0.82, line: '|장학 구분|대상|금액|' },
              body: { jaccard: 0.6, shared_lines: 3, line: '장학금은 학기마다 신청합니다' },
            },
            weak: false,
          }, {
            documentId: 511, title: '2024학년도 장학금 안내', academicYear: 2024, postedAt: '2024-02-08',
            groupKey: '가나대학 장학금 안내', edition: true, renamed: false,
            signals: { title: true, header: true, body: false, boardFormat: true },
            evidence: { title: '장학금안내', header: { best: 0.74, line: '|장학 구분|대상|금액|' } },
            weak: false,
          }, {
            documentId: 530, title: '2026 교외 장학 모음', academicYear: 2026, postedAt: '2026-01-30',
            groupKey: null, edition: false, renamed: true,
            signals: { title: false, header: true, body: false, boardFormat: false },
            evidence: { header: { best: 0.55, line: '|장학 이름|대상|금액|' } },
            weak: true,
          }],
        }, {
          groupKey: '가나대학 교외 장학금', documentCount: 1, years: [2025],
          members: [{
            documentId: 540, title: '2025 교외 장학금 모집', academicYear: 2025, postedAt: '2025-03-02',
            groupKey: '가나대학 교외 장학금', edition: true, renamed: true,
            signals: { title: false, header: true, body: true, boardFormat: false },
            weak: false,
          }],
        }],
        yearChosen: { year: 2026, source: '제목 학년도' },
        year: [
          { year: 2026, source: '제목 학년도', evidence: '2026학년도 장학금 안내' },
          { year: 2026, source: '게시일', evidence: '2026-02-10' },
        ],
        notesInheritedFrom: { documentId: 512, academicYear: 2025 },
      },
      draft: {
        groupKey: '가나대학 장학금 안내', memberIds: [511, 512], academicYear: 2026,
        yearPrimary: false, searchable: true,
        notes: {
          afterReviewed: true, beforeReviewed: true, checkedTables: [1],
          tables: { 1: { after: [1, 2], before: [2] }, 2: { after: [2, 3], before: [] } },
        },
      },
    },
    tables: [{
      tableNumber: 1, title: '장학금 종류', rowsTotal: 6,
      header: ['|장학 구분|대상|금액|', '|---|---|---|'],
      headRows: ['|장학 구분|대상|금액|', '|---|---|---|', '|성적|직전 학기 3.5 이상|등록금 50%|'],
      linesBefore: [
        { n: 1, text: '가. 교내 장학금', key: '가.교내장학금', repeats: 0, candidate: false, source: null, current: false },
        { n: 2, text: '○: 해당, ×: 해당 없음', key: '○:해당,×:해당없음', repeats: 0, candidate: true, source: 'INHERITED', current: true },
      ],
      linesAfter: [
        { n: 1, text: '※ 장학금은 중복하여 받을 수 없음', key: '※장학금은중복하여받을수없음', repeats: 0,
          candidate: true, source: 'INHERITED', current: false },
        { n: 2, text: '※ 성적은 직전 학기 기준임', key: '※성적은직전학기기준임', repeats: 2,
          candidate: true, source: 'RULE', current: false },
        { n: 3, text: '나. 교외 장학금', key: '나.교외장학금', repeats: 0, candidate: false, source: null, current: false },
      ],
      inheritedFrom: { documentId: 512, tableNumber: 1 },
    }, {
      tableNumber: 2, title: '신청 기간', rowsTotal: 4,
      header: ['|학기|신청 기간|발표|', '|---|---|---|'],
      headRows: ['|학기|신청 기간|발표|', '|---|---|---|', '|1학기|2월 3일~2월 14일|2월 28일|', '|2학기|8월 4일~8월 14일|8월 29일|'],
      linesBefore: [],
      linesAfter: [
        { n: 1, text: '다. 신청 방법', key: '다.신청방법', repeats: 0, candidate: false, source: null, current: false },
        { n: 2, text: '※ 기간 안에 학생 포털에서 신청해야 함', key: '※기간안에학생포털에서신청해야함', repeats: 0,
          candidate: true, source: 'RULE', current: true },
        { n: 3, text: '※ 서류는 장학팀<br>방문 제출', key: '※서류는장학팀방문제출', repeats: 1, candidate: true, source: 'RULE', current: false },
        { n: 4, text: '※ 문의: 장학팀(내선 1234)', key: '※문의:장학팀(내선1234)', repeats: 3, candidate: true, source: 'RULE', current: false },
        { n: 5, text: '라. 유의 사항', key: '라.유의사항', repeats: 0, candidate: false, source: null, current: false },
      ],
      inheritedFrom: null,
    }, {
      tableNumber: 3, title: '제출 서류', rowsTotal: 3,
      header: ['|서류|비고|'], headRows: ['|서류|비고|', '|---|---|', '|신청서|학생 포털 출력|'],
      linesBefore: [],
      linesAfter: [{ n: 1, text: '마. 지급', key: '마.지급', repeats: 0, candidate: false, source: null, current: false }],
      inheritedFrom: null,
    }],
    tablesError: null,
    editable: { notes: document.hasStoredFile, reason: document.hasStoredFile ? null : 'ORIGINAL_FILE_MISSING' },
  }
}

// 검토 화면 미리 보기: 사라지는 표가 있는 경우도 보이게 한다
const reviewPreview = {
  ...preview,
  gained: [
    { documentId: 912, tableNumber: 1, title: '장학금 종류', years: [2026, 2025, 2024] },
    { documentId: 912, tableNumber: 2, title: '신청 기간', years: [2026, 2025] },
  ],
  lost: [{ documentId: 530, tableNumber: 1, title: '교외 장학 목록', years: [2026], reason: 'MULTI_MATCH_IN_YEAR' }],
}

// 반영과 검사는 처음 한 번 읽을 때 진행 중, 다음부터 끝남으로 준다(진행 화면을 보려고)
const readCounts = new Map()
function firstRead(key) {
  const count = readCounts.get(key) ?? 0
  readCounts.set(key, count + 1)
  return count === 0
}

function staleDraft() {
  return mockError(409, 'REVIEW_DRAFT_STALE', '다른 사람이 먼저 고쳤어요. 새로 불러와 주세요.')
}

// 검토 반영도 묶음 관리와 같은 반영 기록(changeLog)에 남겨 되돌리기와 최근 반영이 함께 맞게 한다
function applyReviewMock(documentId) {
  const document = documents.find((item) => item.id === documentId)
  const groupKey = review(documentId).review.draft.groupKey
  assertNotApplying([documentId])
  const entry = recordChange('REVIEW', [groupKey], [
    { documentId, field: 'GROUP_KEY', before: document?.groupKey ?? null, after: groupKey, indexStatus: 'DONE' },
  ], { method: 'MIXED', preview: reviewPreview })
  return { changeId: entry.id, status: entry.status, method: entry.method, documents: [{ documentId, method: 'REINDEX' }] }
}

// 검사(명세 6-5절 17, 18번). 시작한 요청의 범위와 항목대로 결과를 준다. 처음 한 번은 진행 중
const checkRuns = new Map()
let nextCheckId = 44

function startCheckMock(body) {
  const checkId = nextCheckId++
  checkRuns.set(checkId, body ?? { scope: 'GROUP', groupKey: '가나대학 학사일정', items: [] })
  return { checkId, status: 'RUNNING' }
}

const CHECK_RESULTS = {
  SAME_YEAR_MULTI: { level: 'WARN', count: 1, rows: [
    { groupKey: '가나대학 학사일정', academicYear: 2026, documentIds: [620, 621], primaryDocumentId: null, tablesLosingTab: 2 },
  ] },
  YEAR_MISSING: { level: 'WARN', count: 1, rows: [{ documentId: 600, groupKey: '가나대학 학사일정', yearCandidates: [] }] },
  TAB_TABLES: { level: 'WARN', count: 2, rows: [
    { documentId: 620, tableNumber: 1, title: '학사일정', editions: 0, reason: 'MULTI_MATCH_IN_YEAR' },
    { documentId: 600, tableNumber: 1, title: '주요 일정', editions: 0, reason: 'NO_YEAR' },
  ], summary: { withTabs: 3, withoutTabs: 2 } },
  NOTES_MISSING: { level: 'OK', count: 0, rows: [] },
  NOTES_CHANGED: { level: 'WARN', count: 1, rows: [{ documentId: 620, tableNumber: 1, added: 1, removed: 0, changeId: 301 }] },
  WEAK_MEMBERS: { level: 'OK', count: 0, rows: [] },
  INDEX_MISMATCH: { level: 'WARN', count: 3, rows: [
    { documentId: 621, field: 'GROUP_KEY', db: '가나대학 학사일정', index: ['가나대학 학사 일정'], fix: 'INDEX_SYNC' },
    { documentId: 600, field: 'INDEX_MISSING', db: null, index: [], fix: 'INDEX_SYNC' },
    // DB에 주석 확인이 없고 색인만 참이면 맞추기 대신 주석 대장을 넣는다
    { documentId: 590, field: 'NOTES_REVIEWED', db: false, index: [true], fix: 'NOTES_IMPORT' },
  ] },
  DUPLICATE_CONTENT: { level: 'OK', count: 0, rows: [] },
}

function check(checkId) {
  const request = checkRuns.get(checkId) ?? { scope: 'GROUP', groupKey: '가나대학 학사일정', items: [] }
  const target = request.scope === 'GROUP' ? request.groupKey : request.scope === 'DOCUMENT' ? String(request.documentId) : null
  const head = { checkId, scope: request.scope, target, startedAt: '2026-12-06T14:40:00' }
  if (firstRead(`check-${checkId}`)) {
    return { ...head, status: 'RUNNING', finishedAt: null, progress: { done: 1, total: 5 }, items: [] }
  }
  const picked = request.items?.length ? request.items : Object.keys(CHECK_RESULTS)
  return {
    ...head, status: 'DONE', finishedAt: '2026-12-06T14:40:02', progress: null,
    items: picked.map((item) => {
      // 전체 범위의 약한 구성원은 세지 않는다(backend와 같은 문구)
      if (item === 'WEAK_MEMBERS' && request.scope === 'ALL') {
        return { item, level: 'SKIPPED', count: 0, rows: [], reason: '전체 범위에서는 약한 구성원을 세지 않아요. 묶음 범위로 검사해 주세요.' }
      }
      return { item, ...CHECK_RESULTS[item] }
    }),
  }
}

function change(changeId) {
  const status = firstRead(`change-${changeId}`) ? 'APPLYING' : 'APPLIED'
  const isRevert = changeId === 305
  return {
    id: changeId, kind: isRevert ? 'REVERT' : 'REVIEW', status, method: 'MIXED', error: null,
    revertsChangeId: isRevert ? 301 : null,
    createdAt: '2026-12-06T14:31:02', finishedAt: status === 'APPLIED' ? '2026-12-06T14:31:09' : null, createdBy: 'admin',
    revertible: !isRevert && status === 'APPLIED',
    revertBlockedReason: isRevert ? 'NOT_LATEST' : status === 'APPLYING' ? 'APPLYING' : null,
    preview: reviewPreview,
    items: [{ documentId: 912, field: 'GROUP_KEY', before: null, after: '가나대학 장학금 안내', indexStatus: 'DONE' }],
    notesLedgerMissing: { 912: 0 },
  }
}

// 묶음 관리(명세 6-3절 10~13번, 6-4절 14~16번, 6-5절 19번). 묶음 작업이 위 문서 값을 실제로 바꾸고 반영 기록을 남겨
// 미리 보기, 반영 진행, 되돌리기, 409를 개발 서버에서 볼 수 있게 한다.
function groupDocument(id, originalName, academicYear, groupKey, extra = {}) {
  return {
    id, originalName, categoryName: '학사', academicYear, fileSize: 120000, chunkCount: 10, processingStatus: 'READY',
    reviewStatus: null, groupKey, searchExcluded: false, yearPrimary: false, hasStoredFile: false, notesLedger: 'NONE',
    notesLedgerMissing: null, lastChangeStatus: null, createdAt: `${academicYear ?? 2025}-02-01T09:00:00`, ...extra,
  }
}

documents.push(
  groupDocument(510, '가나대학_2023학년도_장학금_안내.pdf', 2023, '가나대학 장학금 안내', { categoryName: '장학' }),
  groupDocument(511, '가나대학_2024학년도_장학금_안내.pdf', 2024, '가나대학 장학금 안내', { categoryName: '장학' }),
  groupDocument(600, '가나대학 학사일정 별첨', null, '가나대학 학사일정'),
  groupDocument(595, '가나대학 2024 학사일정.pdf', 2024, '가나대학 학사 일정'),
  groupDocument(700, '가나대학_2025_기숙사_안내.pdf', 2025, '가나대학 기숙사 안내', { categoryName: '생활' }),
  groupDocument(701, '가나대학_2026_기숙사_안내.hwp', 2026, '가나대학 기숙사 안내', { categoryName: '생활' }),
)

// 검토 대기 문서의 초안 묶음(목록의 pendingCount)
const pendingDraftGroups = { 912: '가나대학 장학금 안내' }
const TABLES_PER_DOCUMENT = 2
const TABLE_TITLES = ['주요 일정', '신청 기간']

function mockError(status, code, message, detail = null) {
  return Object.assign(new Error(message), { status, data: null, code, detail })
}

function groupedDocuments(list = documents) {
  const byGroup = new Map()
  for (const item of list) {
    if (!item.groupKey || item.reviewStatus === 'PENDING' || item.reviewStatus === 'REJECTED') continue
    if (!byGroup.has(item.groupKey)) byGroup.set(item.groupKey, [])
    byGroup.get(item.groupKey).push(item)
  }
  return byGroup
}

// 해 탭이 뜨는 문서: 학년도가 있고, 그 해에 문서가 하나뿐이거나 대표인 문서. 그런 해가 둘 이상이어야 탭이 뜬다
function tabbedDocumentIds(members) {
  const byYear = new Map()
  members.filter((item) => item.academicYear != null).forEach((item) => {
    if (!byYear.has(item.academicYear)) byYear.set(item.academicYear, [])
    byYear.get(item.academicYear).push(item)
  })
  const usable = [...byYear.values()]
    .map((items) => (items.length === 1 ? items[0] : items.find((item) => item.yearPrimary)))
    .filter(Boolean)
  return new Set(usable.length >= 2 ? usable.map((item) => item.id) : [])
}

function multiYears(members) {
  const counts = new Map()
  members.filter((item) => item.academicYear != null).forEach((item) => {
    counts.set(item.academicYear, [...(counts.get(item.academicYear) ?? []), item])
  })
  return [...counts.entries()].filter(([, items]) => items.length > 1)
}

// 학년도마다 문서(학년도 큰 순, 빈 학년도 뺌)
function multiYearsAll(members) {
  const byYear = new Map()
  members.filter((item) => item.academicYear != null).forEach((item) => {
    byYear.set(item.academicYear, [...(byYear.get(item.academicYear) ?? []), item])
  })
  return [...byYear.entries()].sort(([a], [b]) => b - a)
}

function groupList(q) {
  return [...groupedDocuments().entries()]
    .filter(([groupKey]) => groupKey.includes(q))
    .map(([groupKey, members]) => ({
      groupKey,
      documentCount: members.length,
      years: [...new Set(members.map((item) => item.academicYear).filter((year) => year != null))].sort(),
      multiDocYears: multiYears(members).map(([academicYear, items]) => ({
        academicYear, documentCount: items.length, primaryDocumentId: items.find((item) => item.yearPrimary)?.id ?? null,
      })),
      missingYearCount: members.filter((item) => item.academicYear == null).length,
      pendingCount: Object.values(pendingDraftGroups).filter((key) => key === groupKey).length,
    }))
    .sort((a, b) => b.documentCount - a.documentCount)
}

function groupDetail(groupKey) {
  const members = groupedDocuments().get(groupKey) ?? []
  if (members.length === 0) {
    throw mockError(404, 'GROUP_NOT_FOUND', '묶음을 찾을 수 없어요.')
  }
  const tabbed = tabbedDocumentIds(members)
  const multiIds = new Set(multiYears(members)
    .filter(([, items]) => !items.some((item) => item.yearPrimary))
    .flatMap(([, items]) => items.map((item) => item.id)))
  const count = (predicate) => members.filter(predicate).length * TABLES_PER_DOCUMENT
  return {
    groupKey,
    documents: members.map((item) => ({
      documentId: item.id, originalName: item.originalName, academicYear: item.academicYear,
      yearPrimary: item.yearPrimary, reviewStatus: item.reviewStatus, searchExcluded: item.searchExcluded,
      postedAt: item.createdAt.slice(0, 10), tableCount: TABLES_PER_DOCUMENT, lastChangeStatus: item.lastChangeStatus,
    })),
    years: multiYearsAll(members).map(([academicYear, items]) => ({
      academicYear,
      documentIds: items.map((item) => item.id),
      primaryDocumentId: items.find((item) => item.yearPrimary)?.id ?? null,
      multi: items.length > 1,
    })),
    tabs: {
      tablesWithTabs: count((item) => tabbed.has(item.id)),
      tablesWithoutTabs: count((item) => !tabbed.has(item.id)),
      reasons: {
        MULTI_MATCH_IN_YEAR: count((item) => !tabbed.has(item.id) && multiIds.has(item.id)),
        YEAR_MISSING: count((item) => item.academicYear == null),
        NO_MATCH: count((item) => !tabbed.has(item.id) && !multiIds.has(item.id) && item.academicYear != null),
      },
    },
  }
}

// 묶음 작업을 문서 목록(list)에 적용하고 바뀐 칸을 돌려준다
function applyGroupMutation(list, change) {
  const items = []
  const set = (item, field, key, value) => {
    if (item[key] === value) return
    items.push({ documentId: item.id, field, before: item[key], after: value, indexStatus: 'DONE' })
    item[key] = value
  }
  const find = (id) => list.find((item) => item.id === id)
  const targets = (ids) => ids.map((id) => {
    const item = find(id)
    if (!item) throw mockError(400, 'GROUP_CHANGE_INVALID', '묶음 작업 값이 올바르지 않아요.', { documentId: id })
    if (item.reviewStatus === 'PENDING' || item.reviewStatus === 'REJECTED') {
      throw mockError(400, 'GROUP_CHANGE_INVALID', '검토 대기 문서는 검토 화면에서 고쳐 주세요.', { documentId: id })
    }
    return item
  })
  const regroup = (item, groupKey) => {
    set(item, 'GROUP_KEY', 'groupKey', groupKey)
    set(item, 'YEAR_PRIMARY', 'yearPrimary', false)
  }
  switch (change.type) {
    case 'MOVE':
      targets(change.documentIds).forEach((item) => regroup(item, change.toGroupKey))
      break
    case 'MERGE':
      list.filter((item) => change.fromGroupKeys.includes(item.groupKey) && item.groupKey !== change.toGroupKey)
        .forEach((item) => regroup(item, change.toGroupKey))
      break
    case 'SPLIT':
      if (groupedDocuments(list).has(change.newGroupKey)) {
        throw mockError(400, 'GROUP_CHANGE_INVALID', '이미 있는 묶음 이름이에요.', { field: 'newGroupKey' })
      }
      targets(change.documentIds).forEach((item) => regroup(item, change.newGroupKey))
      break
    case 'PRIMARY':
      list.filter((item) => item.groupKey === change.groupKey && item.academicYear === change.academicYear)
        .forEach((item) => set(item, 'YEAR_PRIMARY', 'yearPrimary', item.id === change.documentId))
      break
    case 'YEAR':
      targets([change.documentId]).forEach((item) => {
        set(item, 'ACADEMIC_YEAR', 'academicYear', change.academicYear)
        set(item, 'YEAR_PRIMARY', 'yearPrimary', false)
      })
      break
    default:
      throw mockError(400, 'GROUP_CHANGE_INVALID', '묶음 작업 값이 올바르지 않아요.')
  }
  return items
}

function touchedGroupKeys(list, change) {
  const keys = new Set([change.groupKey, change.toGroupKey, change.newGroupKey, ...(change.fromGroupKeys ?? [])])
  ;(change.documentIds ?? [change.documentId]).forEach((id) => keys.add(list.find((item) => item.id === id)?.groupKey))
  keys.delete(undefined)
  keys.delete(null)
  return [...keys]
}

function tabTables(list, groupKeys) {
  const grouped = groupedDocuments(list)
  const tables = new Map()
  groupKeys.forEach((groupKey) => {
    const members = grouped.get(groupKey) ?? []
    const tabbed = tabbedDocumentIds(members)
    const years = [...new Set(members.filter((item) => tabbed.has(item.id)).map((item) => item.academicYear))].sort((a, b) => b - a)
    members.filter((item) => tabbed.has(item.id)).forEach((item) => {
      TABLE_TITLES.forEach((title, index) => {
        tables.set(`${item.id}-${index + 1}`, { documentId: item.id, tableNumber: index + 1, title, years })
      })
    })
  })
  return tables
}

function groupPreview(change) {
  const after = structuredClone(documents)
  const keys = touchedGroupKeys(documents, change)
  applyGroupMutation(after, change)
  const allKeys = [...new Set([...keys, ...touchedGroupKeys(after, change)])]
  const beforeTables = tabTables(documents, allKeys)
  const afterTables = tabTables(after, allKeys)
  const afterGroups = groupedDocuments(after)
  const beforeGroups = groupedDocuments()
  const warnings = []
  allKeys.forEach((groupKey) => {
    const members = afterGroups.get(groupKey) ?? []
    multiYears(members).filter(([, items]) => !items.some((item) => item.yearPrimary)).forEach(([academicYear, items]) => {
      warnings.push({
        code: 'MULTI_MATCH_IN_YEAR', groupKey, academicYear,
        message: `${academicYear}학년도에 문서가 둘 이상이라 표 ${items.length * TABLES_PER_DOCUMENT}개가 탭에서 빠져요. 대표 문서를 고르세요.`,
      })
    })
    members.filter((item) => item.academicYear == null).forEach((item) => {
      warnings.push({
        code: 'YEAR_MISSING', groupKey, documentId: item.id,
        message: `${item.originalName}에 학년도가 없어 해 탭에 들지 않아요.`,
      })
    })
    if ((beforeGroups.get(groupKey)?.length ?? 0) >= 2 && members.length === 1) {
      warnings.push({ code: 'GROUP_EMPTIED', groupKey, message: '이 묶음에 문서가 하나만 남아 해 탭이 뜨지 않아요.' })
    }
  })
  // 사라지는 표의 까닭(판 찾기 이름): 반영 뒤 그 문서의 상태로 정한다
  const lostReason = (documentId) => {
    const item = after.find((document) => document.id === documentId)
    if (!item?.groupKey) return 'NO_GROUP'
    if (item.academicYear == null) return 'YEAR_MISSING'
    const sameYear = (afterGroups.get(item.groupKey) ?? []).filter((other) => other.academicYear === item.academicYear)
    if (sameYear.length > 1 && !sameYear.some((other) => other.yearPrimary)) return 'MULTI_MATCH_IN_YEAR'
    return 'NO_OTHER_YEAR'
  }
  return {
    tablesBefore: beforeTables.size,
    tablesAfter: afterTables.size,
    gained: [...afterTables].filter(([key]) => !beforeTables.has(key)).map(([, table]) => table),
    lost: [...beforeTables].filter(([key]) => !afterTables.has(key))
      .map(([, table]) => ({ ...table, reason: lostReason(table.documentId) })),
    unchanged: [...afterTables.keys()].filter((key) => beforeTables.has(key)).length,
    groups: allKeys.map((groupKey) => ({
      groupKey,
      documentsBefore: beforeGroups.get(groupKey)?.length ?? 0,
      documentsAfter: afterGroups.get(groupKey)?.length ?? 0,
    })),
    warnings,
  }
}

const changeLog = [
  { id: 290, kind: 'IMPORT', status: 'APPLIED', method: 'DB_ONLY', groupKeys: ['가나대학 학사일정'], createdAt: '2026-12-05T10:00:00', items: [] },
  { id: 298, kind: 'MOVE', status: 'MISMATCH', method: 'METADATA', groupKeys: ['가나대학 학사일정'], createdAt: '2026-12-06T11:12:40',
    items: [{ documentId: 621, field: 'GROUP_KEY', before: '가나대학 학사 일정', after: '가나대학 학사일정', indexStatus: 'FAILED' }] },
  { id: 301, kind: 'REVIEW', status: 'APPLIED', method: 'MIXED', groupKeys: ['가나대학 장학금 안내'], createdAt: '2026-12-06T14:31:02',
    items: [{ documentId: 512, field: 'NOTES_LEDGER', before: null, after: '{"reviewed":{}}', indexStatus: 'DONE' }] },
]
let nextChangeId = 310

// 되돌릴 수 없는 까닭 코드(backend revertBlockedReason). 되돌릴 수 있으면 null
function revertBlockedReason(entry) {
  if (entry.kind === 'IMPORT' || entry.kind === 'INDEX_SYNC') return 'KIND_NOT_REVERTIBLE'
  if (entry.status === 'APPLYING') return 'APPLYING'
  if (entry.status === 'REVERTED') return 'ALREADY_REVERTED'
  if (entry.status === 'FAILED') return 'FAILED'
  if (entry.status === 'MISMATCH') return 'MISMATCH'
  const ids = new Set(entry.items.map((item) => item.documentId))
  const later = changeLog.some((other) => other.id > entry.id && other.status === 'APPLIED' && other.kind !== 'INDEX_SYNC'
    && other.items.some((item) => ids.has(item.documentId)))
  return later ? 'NOT_LATEST' : null
}

function isRevertible(entry) {
  return revertBlockedReason(entry) == null
}

function changeView(entry, { withItems = true } = {}) {
  const { groupKeys: _groupKeys, items, pollsLeft: _pollsLeft, ...rest } = entry
  const view = {
    ...rest, error: entry.error ?? null, finishedAt: entry.status === 'APPLYING' ? null : entry.createdAt,
    revertsChangeId: entry.revertsChangeId ?? null, createdBy: 'admin', revertible: isRevertible(entry),
    revertBlockedReason: revertBlockedReason(entry), preview: entry.preview ?? null,
    notesLedgerMissing: entry.notesLedgerMissing ?? {},
  }
  return withItems ? { ...view, items } : view
}

// 같은 문서에 반영 중인 기록이 있으면 409(명세 5-5절). 값을 바꾸기 전에 부른다
function assertNotApplying(documentIds) {
  const applying = changeLog.find((entry) => entry.status === 'APPLYING'
    && entry.items.some((item) => documentIds.includes(item.documentId)))
  if (applying) throw mockError(409, 'CHANGE_IN_PROGRESS', '이 문서는 반영 중이에요.')
}

function recordChange(kind, groupKeys, items, extra = {}) {
  const entry = {
    id: nextChangeId++, kind, status: 'APPLYING', method: 'METADATA', groupKeys, items, pollsLeft: 2,
    createdAt: new Date(Date.now() + 9 * 3600 * 1000).toISOString().slice(0, 19), ...extra,
  }
  items.forEach((item) => {
    const target = documents.find((document) => document.id === item.documentId)
    if (target) target.lastChangeStatus = 'APPLIED'
  })
  changeLog.push(entry)
  return entry
}

function applyGroupChangeMock(change) {
  const keys = touchedGroupKeys(documents, change)
  const preview = groupPreview(change)
  assertNotApplying(applyGroupMutation(structuredClone(documents), change).map((item) => item.documentId))
  const items = applyGroupMutation(documents, change)
  const entry = recordChange(change.type, [...new Set([...keys, ...touchedGroupKeys(documents, change)])], items, {
    method: change.type === 'PRIMARY' ? 'DB_ONLY' : 'METADATA',
    preview,
  })
  return { changeId: entry.id, status: entry.status, method: entry.method }
}

function revertChangeMock(changeId) {
  const entry = changeLog.find((item) => item.id === changeId)
  if (!entry) throw mockError(404, 'CHANGE_NOT_FOUND', '반영 기록을 찾을 수 없어요.')
  const blocked = revertBlockedReason(entry)
  if (blocked && blocked !== 'NOT_LATEST') {
    throw mockError(409, 'CHANGE_NOT_REVERTIBLE', '되돌릴 수 없는 기록이에요.')
  }
  if (blocked === 'NOT_LATEST') {
    const blocking = changeLog.filter((other) => other.id > entry.id && other.status === 'APPLIED').at(-1)
    throw mockError(409, 'CHANGE_NOT_LATEST', '더 최근 반영이 있어 되돌릴 수 없어요.', { blockingChangeId: blocking?.id ?? null })
  }
  assertNotApplying(entry.items.map((item) => item.documentId))
  const keyOf = { GROUP_KEY: 'groupKey', ACADEMIC_YEAR: 'academicYear', YEAR_PRIMARY: 'yearPrimary' }
  const items = entry.items.map((item) => {
    const target = documents.find((document) => document.id === item.documentId)
    if (target && keyOf[item.field]) target[keyOf[item.field]] = item.before
    return { ...item, before: item.after, after: item.before }
  })
  entry.status = 'REVERTED'
  const revert = recordChange('REVERT', entry.groupKeys, items, { revertsChangeId: entry.id })
  return { changeId: revert.id, status: revert.status, revertsChangeId: entry.id }
}

function syncIndexMock(documentIds) {
  assertNotApplying(documentIds)
  const items = documentIds.map((documentId) => ({ documentId, field: 'INDEX', before: null, after: null, indexStatus: 'DONE' }))
  const groupKeys = [...new Set(documentIds.map((id) => documents.find((item) => item.id === id)?.groupKey).filter(Boolean))]
  const entry = recordChange('INDEX_SYNC', groupKeys, items, { method: 'REINDEX' })
  changeLog.filter((other) => other.status === 'MISMATCH' && other.items.some((item) => documentIds.includes(item.documentId)))
    .forEach((other) => { other.status = 'APPLIED' })
  return { changeId: entry.id, status: entry.status, method: entry.method }
}

function readChange(changeId) {
  const entry = changeLog.find((item) => item.id === changeId)
  if (!entry) return change(changeId)
  if (entry.status === 'APPLYING') {
    entry.pollsLeft -= 1
    if (entry.pollsLeft <= 0) entry.status = 'APPLIED'
  }
  return changeView(entry)
}

function listChangesMock(query) {
  const groupKey = query.get('groupKey')
  const documentId = Number(query.get('documentId'))
  const page = Number(query.get('page')) || 0
  const size = Number(query.get('size')) || 20
  const found = changeLog
    .filter((entry) => (!groupKey || entry.groupKeys.includes(groupKey))
      && (!documentId || entry.items.some((item) => item.documentId === documentId)))
    .sort((a, b) => b.id - a.id)
  return {
    changes: found.slice(page * size, (page + 1) * size).map((entry) => changeView(entry, { withItems: false })),
    total: found.length,
    page,
    size,
  }
}

let nextDocumentId = 1000

function upload(body) {
  const file = body instanceof FormData ? body.get('file') : null
  const document = {
    id: nextDocumentId++, originalName: file?.name ?? '새 문서.pdf', categoryName: null,
    academicYear: Number(body?.get?.('academicYear')) || null, fileSize: file?.size ?? 0, chunkCount: 0,
    processingStatus: 'READY', reviewStatus: 'PENDING', groupKey: null, searchExcluded: true, yearPrimary: false,
    hasStoredFile: true, notesLedger: 'NONE', notesLedgerMissing: null, lastChangeStatus: null,
    createdAt: new Date().toISOString().slice(0, 19),
  }
  documents.unshift(document)
  return {
    documentId: document.id, originalName: document.originalName, fileSize: document.fileSize, chunkCount: 0,
    processingDurationMs: null, processingStatus: 'PROCESSING', reviewStatus: 'PENDING', hasStoredFile: true,
  }
}

// [메서드, 경로 정규식, 응답 함수(정규식 결과, 요청 본문, 쿼리)]
const ROUTES = [
  ['GET', /^\/documents$/, () => documents.map((item) => ({ ...item }))],
  ['POST', /^\/documents$/, (_, body) => upload(body)],
  ['GET', /^\/documents\/(\d+)\/progress$/, () => ({ percent: 100, status: 'completed', message: '문서 처리가 완료되었습니다.' })],
  ['GET', /^\/documents\/(\d+)\/chunks$/, (match) => [
    { id: `${match[1]}-0`, chunkIndex: 0, content: '가나대학 예시 청크입니다.' },
  ]],
  ['DELETE', /^\/documents\/(\d+)$/, (match) => {
    const index = documents.findIndex((item) => item.id === Number(match[1]))
    if (index >= 0) documents.splice(index, 1)
    return null
  }],
  ['POST', /^\/admin\/documents\/(\d+)\/file$/, (match) => {
    const document = documents.find((item) => item.id === Number(match[1]))
    if (document) document.hasStoredFile = true
    return { documentId: Number(match[1]), hasStoredFile: true }
  }],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/candidates$/, () => ({ reviewId: 77, candidatesStatus: 'RUNNING' })],
  ['GET', /^\/admin\/documents\/(\d+)\/review$/, (match) => review(Number(match[1]))],
  ['PUT', /^\/admin\/documents\/(\d+)\/review$/, (match, body) => {
    // 913은 다른 사람이 먼저 고친 경우(409)를 보이려고 둔다
    if (Number(match[1]) === 913) throw staleDraft()
    // 응답은 GET과 같은 검토 화면 전체(backend B3 결과 1번)
    draftVersions.set(Number(match[1]), (body?.draftVersion ?? 0) + 1)
    return review(Number(match[1]))
  }],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/preview$/, () => reviewPreview],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/apply$/, (match) => applyReviewMock(Number(match[1]))],
  ['GET', /^\/admin\/documents\/(\d+)\/review\/inherit$/, (_, __, query) => ({
    fromDocumentId: Number(query.get('fromDocumentId')), fromAcademicYear: 2025,
    tables: [
      { tableNumber: 1, fromTableNumber: 1, after: [1], before: [2], unmatchedLines: 1 },
      { tableNumber: 2, fromTableNumber: 2, after: [2, 3, 4], before: [], unmatchedLines: 0 },
    ],
    unmatchedTables: [3],
  })],
  ['GET', /^\/admin\/document-groups$/, (_, __, query) => {
    const found = groupList((query.get('q') ?? '').trim())
    const size = Number(query.get('size')) || 50
    return { total: found.length, groups: found.slice(0, size) }
  }],
  ['GET', /^\/admin\/document-groups\/detail$/, (_, __, query) => groupDetail(query.get('groupKey'))],
  ['POST', /^\/admin\/document-groups\/changes\/preview$/, (_, body) => groupPreview(body)],
  ['POST', /^\/admin\/document-groups\/changes$/, (_, body) => applyGroupChangeMock(body)],
  ['GET', /^\/admin\/changes\/(\d+)$/, (match) => readChange(Number(match[1]))],
  ['GET', /^\/admin\/changes$/, (_, __, query) => listChangesMock(query)],
  ['POST', /^\/admin\/changes\/(\d+)\/revert$/, (match) => revertChangeMock(Number(match[1]))],
  ['POST', /^\/admin\/checks$/, (_, body) => startCheckMock(body)],
  ['GET', /^\/admin\/checks\/(\d+)$/, (match) => check(Number(match[1]))],
  ['POST', /^\/admin\/index-sync$/, (_, body) => syncIndexMock(body?.documentIds ?? [])],
]

export async function mockAdminResponse(path, options = {}) {
  const method = (options.method ?? 'GET').toUpperCase()
  const [pathname, search = ''] = path.split('?')
  const query = new URLSearchParams(search)
  await new Promise((resolve) => window.setTimeout(resolve, 250))
  for (const [routeMethod, pattern, respond] of ROUTES) {
    const match = pathname.match(pattern)
    if (routeMethod === method && match) {
      return structuredClone(respond(match, options.body, query) ?? null)
    }
  }
  throw new Error(`모의 응답이 없는 요청이에요: ${method} ${pathname}`)
}
