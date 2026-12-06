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
