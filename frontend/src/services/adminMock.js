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

const groups = [
  {
    groupKey: '가나대학 장학금 안내', documentCount: 4, years: [2023, 2024, 2025, 2026],
    multiDocYears: [], missingYearCount: 0, pendingCount: 1,
  },
  {
    groupKey: '가나대학 학사일정', documentCount: 5, years: [2025, 2026],
    multiDocYears: [{ academicYear: 2026, documentCount: 2, primaryDocumentId: null }],
    missingYearCount: 1, pendingCount: 0,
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
      id: 77, state: 'OPEN', decision: null, method: 'RULE', draftVersion: 3,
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
        groupKey: '가나대학 장학금 안내', memberIds: [510, 511, 512], academicYear: 2026,
        yearPrimary: false, searchable: true,
        notes: { afterReviewed: true, beforeReviewed: true, tables: { 1: { after: [1, 2], before: [] } } },
      },
    },
    tables: [{
      tableNumber: 1, title: '장학금 종류', rowsTotal: 6,
      header: ['|장학 구분|대상|금액|', '|---|---|---|'],
      headRows: ['|장학 구분|대상|금액|', '|---|---|---|', '|성적|직전 학기 3.5 이상|등록금 50%|'],
      linesBefore: [{ n: 1, text: '가. 교내 장학금', key: '가.교내장학금', repeats: 0, candidate: false, source: null, current: false }],
      linesAfter: [
        { n: 1, text: '※ 장학금은 중복하여 받을 수 없음', key: '※장학금은중복하여받을수없음', repeats: 0,
          candidate: true, source: 'INHERITED', current: false },
        { n: 2, text: '※ 성적은 직전 학기 기준임', key: '※성적은직전학기기준임', repeats: 2,
          candidate: true, source: 'RULE', current: false },
        { n: 3, text: '나. 교외 장학금', key: '나.교외장학금', repeats: 0, candidate: false, source: null, current: false },
      ],
      inheritedFrom: { documentId: 512, tableNumber: 1 },
    }],
    tablesError: null,
    editable: { notes: document.hasStoredFile, reason: document.hasStoredFile ? null : 'ORIGINAL_FILE_MISSING' },
  }
}

function groupDetail(groupKey) {
  const members = documents.filter((item) => item.groupKey === groupKey)
  if (members.length === 0) {
    throw new Error('묶음을 찾을 수 없어요.')
  }
  return {
    groupKey,
    documents: members.map((item) => ({
      documentId: item.id, originalName: item.originalName, academicYear: item.academicYear,
      yearPrimary: item.yearPrimary, reviewStatus: item.reviewStatus, searchExcluded: item.searchExcluded,
      postedAt: item.createdAt.slice(0, 10), tableCount: 2,
    })),
    tabs: { tablesWithTabs: 0, tablesWithoutTabs: 6, reasons: { MULTI_MATCH_IN_YEAR: 4, NO_MATCH: 2 } },
  }
}

function check(checkId) {
  return {
    checkId, scope: 'GROUP', target: '가나대학 학사일정', status: 'DONE',
    startedAt: '2026-12-06T14:40:00', finishedAt: '2026-12-06T14:40:02',
    items: [
      { item: 'SAME_YEAR_MULTI', level: 'WARN', count: 1, rows: [
        { groupKey: '가나대학 학사일정', academicYear: 2026, documentIds: [620, 621], primaryDocumentId: null, tablesLosingTab: 2 },
      ] },
      { item: 'YEAR_MISSING', level: 'OK', count: 0, rows: [] },
      { item: 'INDEX_MISMATCH', level: 'WARN', count: 1, rows: [
        { documentId: 621, field: 'GROUP_KEY', db: '가나대학 학사일정', index: ['가나대학 학사 일정'], fix: 'INDEX_SYNC' },
      ] },
    ],
  }
}

function change(changeId) {
  return {
    id: changeId, kind: 'REVIEW', status: 'APPLIED', method: 'MIXED', error: null,
    createdAt: '2026-12-06T14:31:02', finishedAt: '2026-12-06T14:31:09', createdBy: 'admin',
    revertible: true, preview: { gained: 2, lost: 0 },
    items: [{ documentId: 912, field: 'GROUP_KEY', before: null, after: '가나대학 장학금 안내', indexStatus: 'DONE' }],
    notesLedgerMissing: { 912: 0 },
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
  ['POST', /^\/admin\/documents\/(\d+)\/file$/, (match) => ({ documentId: Number(match[1]), hasStoredFile: true })],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/candidates$/, () => ({ reviewId: 77, candidatesStatus: 'RUNNING' })],
  ['GET', /^\/admin\/documents\/(\d+)\/review$/, (match) => review(Number(match[1]))],
  ['PUT', /^\/admin\/documents\/(\d+)\/review$/, (match, body) => ({
    ...review(Number(match[1])).review, draftVersion: (body?.draftVersion ?? 0) + 1,
  })],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/preview$/, () => preview],
  ['POST', /^\/admin\/documents\/(\d+)\/review\/apply$/, (match) => ({
    changeId: 301, status: 'APPLYING', method: 'MIXED',
    documents: [{ documentId: Number(match[1]), method: 'REINDEX' }],
  })],
  ['GET', /^\/admin\/documents\/(\d+)\/review\/inherit$/, (_, __, query) => ({
    fromDocumentId: Number(query.get('fromDocumentId')), fromAcademicYear: 2025,
    tables: [{ tableNumber: 1, fromTableNumber: 1, after: [1], before: [], unmatchedLines: 1 }],
    unmatchedTables: [3],
  })],
  ['GET', /^\/admin\/document-groups$/, (_, __, query) => {
    const q = (query.get('q') ?? '').trim()
    const found = groups.filter((group) => group.groupKey.includes(q))
    return { total: found.length, groups: found }
  }],
  ['GET', /^\/admin\/document-groups\/detail$/, (_, __, query) => groupDetail(query.get('groupKey'))],
  ['POST', /^\/admin\/document-groups\/changes\/preview$/, () => preview],
  ['POST', /^\/admin\/document-groups\/changes$/, () => ({ changeId: 302, status: 'APPLYING', method: 'METADATA' })],
  ['GET', /^\/admin\/changes\/(\d+)$/, (match) => change(Number(match[1]))],
  ['GET', /^\/admin\/changes$/, () => {
    const { items: _items, ...summary } = change(301)
    return [summary]
  }],
  ['POST', /^\/admin\/changes\/(\d+)\/revert$/, (match) => ({
    changeId: 305, status: 'APPLYING', revertsChangeId: Number(match[1]),
  })],
  ['POST', /^\/admin\/checks$/, () => ({ checkId: 44, status: 'RUNNING' })],
  ['GET', /^\/admin\/checks\/(\d+)$/, (match) => check(Number(match[1]))],
  ['POST', /^\/admin\/index-sync$/, () => ({ changeId: 303, status: 'APPLYING' })],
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
