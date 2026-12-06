// 화면마다 번호 설명(관리자 문서 등록 기능 명세 9-5절). id는 그 화면 컴포넌트의 data-guide 값이다.
// 제목은 2~5낱말, 설명은 동사로 시작하는 해요체 한 줄. 번호는 목록 순서로 매긴다.
// 검토, 표 주석, 묶음 관리 화면의 설명은 그 화면이 생긴 뒤 채운다.

export const GUIDE_SCREENS = [
  { id: 'documents', label: '문서 관리' },
  { id: 'review', label: '검토' },
  { id: 'notes', label: '표 주석' },
  { id: 'groups', label: '묶음 관리' },
]

export const GUIDE_STEPS = {
  documents: [
    { id: 'doc-1', title: '검토 대기', body: '「검토하기」로 가장 오래된 대기 문서를 열어요.' },
    { id: 'doc-2', title: '문서 올리기', body: '끌어 놓거나 눌러 고르면 검토 대기로 올라가요.' },
    { id: 'doc-3', title: '목록 거르기', body: '칩을 눌러 거르고 이름으로 찾아요.' },
    { id: 'doc-4', title: '문서 행', body: '「검토」를 눌러 묶음과 표 주석을 고쳐요.' },
    { id: 'doc-5', title: '색인 어긋남', body: '「색인 맞추기」로 색인을 DB 값에 맞춰요.' },
  ],
  review: [],
  notes: [],
  groups: [
    { id: 'grpm-1', title: '같은 해 여럿', body: '「먼저 보기」로 해 탭이 안 뜨는 묶음부터 봐요.' },
    { id: 'grpm-2', title: '묶음 찾기', body: '이름으로 찾고 칩을 눌러 걸러요.' },
    { id: 'grpm-3', title: '묶음 목록', body: '행을 누르면 그 묶음의 문서가 열려요.' },
    { id: 'grpm-4', title: '해마다 문서', body: '같은 해 문서가 여럿이면 「대표」를 골라요.' },
    { id: 'grpm-5', title: '묶음 작업', body: '문서를 골라 옮기고 나누고 학년도를 고쳐요.' },
    { id: 'grpm-6', title: '최근 반영', body: '「되돌리기」로 직전 상태로 돌아가요.' },
  ],
}

export function guideStepsFor(screen) {
  return GUIDE_STEPS[screen] ?? []
}
