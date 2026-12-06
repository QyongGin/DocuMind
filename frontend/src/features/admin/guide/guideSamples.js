// 안내 섹션이 실제 화면 컴포넌트를 그릴 때 넣는 예시 데이터. 지어낸 가나대학 값이고 API를 부르지 않는다.
// 값은 관리자 문서 등록 기능 명세 6절 응답 예시와 같다.

export const SAMPLE_CATEGORIES = [
  { id: 1, name: '학사' },
  { id: 2, name: '장학' },
]

export const SAMPLE_DOCUMENTS = [
  {
    id: 912, originalName: '가나대학_2026학년도_장학금_안내.pdf', categoryName: '장학', academicYear: 2026,
    fileSize: 184233, chunkCount: 14, processingStatus: 'READY', reviewStatus: 'PENDING', groupKey: null,
    hasStoredFile: true, lastChangeStatus: null, createdAt: '2026-12-06T14:20:11',
  },
  {
    id: 620, originalName: '가나대학_2026_학사일정.pdf', categoryName: '학사', academicYear: 2026,
    fileSize: 210554, chunkCount: 22, processingStatus: 'READY', reviewStatus: 'APPROVED', groupKey: '가나대학 학사일정',
    hasStoredFile: true, lastChangeStatus: 'APPLIED', createdAt: '2026-01-05T09:12:00',
  },
  {
    id: 621, originalName: '2026 학사일정 공지', categoryName: '학사', academicYear: 2026,
    fileSize: 40210, chunkCount: 6, processingStatus: 'READY', reviewStatus: null, groupKey: '가나대학 학사일정',
    hasStoredFile: false, lastChangeStatus: 'MISMATCH', createdAt: '2026-01-05T09:20:00',
  },
]

// 검토 화면(명세 6-2절 5번 응답 모양). 2026학년도 문서가 묶음에 이미 있어 대표 문서 고르기(grp-5)가 보이게 했다
export const SAMPLE_REVIEW = {
  document: {
    id: 912, originalName: '가나대학_2026학년도_장학금_안내.pdf', reviewStatus: 'PENDING', processingStatus: 'READY',
    hasStoredFile: true, searchExcluded: true, originTitle: '2026학년도 장학금 안내', sourcePostedAt: '2026-02-10',
  },
  current: { groupKey: null, academicYear: 2026, yearPrimary: false, searchExcluded: true, notesLedger: null },
  review: {
    id: 77, state: 'OPEN', decision: null, method: 'RULE', draftVersion: 3, candidatesStatus: 'READY', candidatesError: null,
    candidates: {
      group: [{
        groupKey: '가나대학 장학금 안내', documentCount: 3, years: [2024, 2025, 2026],
        members: [
          {
            documentId: 512, title: '2025학년도 장학금 안내', academicYear: 2025, postedAt: '2025-02-12',
            groupKey: '가나대학 장학금 안내', edition: true, renamed: false,
            signals: { title: true, header: true, body: true, boardFormat: true },
            evidence: { title: '장학금안내', header: { matched_tables: 1, tables_a: 1, tables_b: 1, best: 0.82, line: '|장학 구분|대상|금액|' } },
            weak: false,
          },
          {
            documentId: 515, title: '2026학년도 장학금 안내(정정)', academicYear: 2026, postedAt: '2026-03-02',
            groupKey: '가나대학 장학금 안내', edition: true, renamed: true,
            signals: { title: true, header: true, body: false, boardFormat: true },
            weak: false,
          },
        ],
      }],
      yearChosen: { year: 2026, source: '제목 학년도' },
      year: [
        { year: 2026, source: '제목 학년도', evidence: '2026학년도 장학금 안내' },
        { year: 2026, source: '게시일', evidence: '2026-02-10' },
      ],
      notesInheritedFrom: { documentId: 512, academicYear: 2025 },
    },
    draft: {
      groupKey: '가나대학 장학금 안내', memberIds: [511, 512, 515], academicYear: 2026, yearPrimary: false, searchable: true,
      notes: { afterReviewed: true, beforeReviewed: true, checkedTables: [1], tables: { 1: { after: [1, 2], before: [] } } },
    },
  },
  tables: [
    {
      tableNumber: 1, title: '장학금 종류', rowsTotal: 6,
      header: ['|장학 구분|대상|금액|', '|---|---|---|'],
      headRows: ['|장학 구분|대상|금액|', '|---|---|---|', '|성적|직전 학기 3.5 이상|등록금 50%|'],
      linesBefore: [{ n: 1, text: '가. 교내 장학금', key: '가.교내장학금', repeats: 0, candidate: false, source: null, current: false }],
      linesAfter: [
        { n: 1, text: '※ 장학금은 중복하여 받을 수 없음', key: '※장학금은중복하여받을수없음', repeats: 0, candidate: true, source: 'INHERITED', current: false },
        { n: 2, text: '※ 성적은 직전 학기 기준임', key: '※성적은직전학기기준임', repeats: 2, candidate: true, source: 'RULE', current: false },
        { n: 3, text: '나. 교외 장학금', key: '나.교외장학금', repeats: 0, candidate: false, source: null, current: false },
      ],
      inheritedFrom: { documentId: 512, tableNumber: 1 },
    },
    {
      tableNumber: 2, title: '신청 일정', rowsTotal: 3,
      header: ['|구분|기간|', '|---|---|'],
      headRows: ['|구분|기간|', '|---|---|', '|1학기|3월 2일~3월 13일|'],
      linesBefore: [],
      linesAfter: [{ n: 1, text: '※ 일정은 변동될 수 있음', key: '※일정은변동될수있음', repeats: 4, candidate: true, source: 'RULE', current: false }],
      inheritedFrom: null,
    },
  ],
  tablesError: null,
  editable: { notes: true, reason: null },
}

// 구성원 행에 보일 제목과 학년도(후보에 없는 구성원)
export const SAMPLE_KNOWN_DOCUMENTS = {
  511: { title: '2024학년도 장학금 안내', academicYear: 2024, postedAt: '2024-02-14' },
}

// 검사 결과(명세 8절 모양)
export const SAMPLE_CHECK_RUN = {
  status: 'done',
  error: '',
  result: {
    checkId: 44, scope: 'GROUP', target: '가나대학 장학금 안내', status: 'DONE',
    startedAt: '2026-12-06T14:40:00', finishedAt: '2026-12-06T14:40:02', progress: null,
    items: [
      { item: 'SAME_YEAR_MULTI', level: 'WARN', count: 1, rows: [
        { groupKey: '가나대학 장학금 안내', academicYear: 2026, documentIds: [912, 515], primaryDocumentId: null, tablesLosingTab: 2 },
      ] },
      { item: 'YEAR_MISSING', level: 'OK', count: 0, rows: [] },
      { item: 'INDEX_MISMATCH', level: 'WARN', count: 1, rows: [
        { documentId: 511, field: 'GROUP_KEY', db: '가나대학 장학금 안내', index: ['가나대학 장학 안내'], fix: 'INDEX_SYNC' },
      ] },
    ],
  },
}

// 묶음 관리(명세 6-3절 10, 11번, 6-4절 15번)
export const SAMPLE_GROUPS = [
  {
    groupKey: '가나대학 학사일정', documentCount: 3, years: [2025, 2026],
    multiDocYears: [{ academicYear: 2026, documentCount: 2, primaryDocumentId: null }], missingYearCount: 0, pendingCount: 0,
  },
  {
    groupKey: '가나대학 장학금 안내', documentCount: 3, years: [2023, 2024, 2025],
    multiDocYears: [], missingYearCount: 0, pendingCount: 1,
  },
]

export const SAMPLE_GROUP_DETAIL = {
  groupKey: '가나대학 학사일정',
  documents: [
    { documentId: 620, originalName: '가나대학_2026_학사일정.pdf', academicYear: 2026, yearPrimary: false,
      reviewStatus: null, searchExcluded: false, postedAt: '2026-01-05', tableCount: 2, lastChangeStatus: null },
    { documentId: 621, originalName: '2026 학사일정 공지', academicYear: 2026, yearPrimary: false,
      reviewStatus: null, searchExcluded: false, postedAt: '2026-01-05', tableCount: 2, lastChangeStatus: 'MISMATCH' },
    { documentId: 590, originalName: '가나대학_2025_학사일정.pdf', academicYear: 2025, yearPrimary: false,
      reviewStatus: null, searchExcluded: true, postedAt: '2025-01-07', tableCount: 2, lastChangeStatus: null },
  ],
  years: [
    { academicYear: 2026, documentIds: [620, 621], primaryDocumentId: null, multi: true },
    { academicYear: 2025, documentIds: [590], primaryDocumentId: null, multi: false },
  ],
  tabs: { tablesWithTabs: 0, tablesWithoutTabs: 6, reasons: { MULTI_MATCH_IN_YEAR: 4, NO_MATCH: 2 } },
}

export const SAMPLE_GROUP_CHANGES = [
  {
    id: 302, kind: 'MOVE', status: 'APPLIED', method: 'METADATA', error: null, revertsChangeId: null,
    createdAt: '2026-12-06T14:40:10', finishedAt: '2026-12-06T14:40:14', createdBy: 'admin',
    revertible: true, revertBlockedReason: null, preview: null, notesLedgerMissing: {},
  },
  {
    id: 290, kind: 'IMPORT', status: 'APPLIED', method: 'DB_ONLY', error: null, revertsChangeId: null,
    createdAt: '2026-12-05T10:00:00', finishedAt: '2026-12-05T10:00:01', createdBy: 'admin',
    revertible: false, revertBlockedReason: 'KIND_NOT_REVERTIBLE', preview: null, notesLedgerMissing: {},
  },
]

// 미리 보기(명세 6-7절). 대표 문서를 고르면 2026학년도 표 둘에 해 탭이 생기고 표 하나는 사라지는 예
export const SAMPLE_PREVIEW = {
  tablesBefore: 1, tablesAfter: 2,
  gained: [
    { documentId: 620, tableNumber: 1, title: '주요 일정', years: [2026, 2025] },
    { documentId: 620, tableNumber: 2, title: '신청 기간', years: [2026, 2025] },
  ],
  lost: [{ documentId: 621, tableNumber: 1, title: '주요 일정', years: [2026, 2025], reason: 'MULTI_MATCH_IN_YEAR' }],
  unchanged: 0,
  groups: [{ groupKey: '가나대학 학사일정', documentsBefore: 3, documentsAfter: 3 }],
  warnings: [{
    code: 'YEAR_MISSING', groupKey: '가나대학 학사일정', documentId: 600,
    message: '가나대학 학사일정 별첨에 학년도가 없어 해 탭에 들지 않아요.',
  }],
}

export const SAMPLE_DOCUMENT_NAMES = {
  600: '가나대학 학사일정 별첨',
  620: '가나대학_2026_학사일정.pdf',
  621: '2026 학사일정 공지',
}
