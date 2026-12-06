// 관리자 화면의 섹션 지도. 섹션 하나가 한 줄이다.
// 새 화면은 여기에 한 줄을 더하면 메뉴(menu: true)와 주소 쿼리(?section=)에 함께 붙는다.
// load가 있는 섹션은 AdminDashboardPage가 그 컴포넌트를 불러 그린다(그 페이지를 고치지 않아도 된다).
// load는 함수 안의 import라 node --test에서 이 파일을 읽어도 .jsx를 불러오지 않는다.
//
// 줄의 칸:
// - id: 주소 쿼리 section 값
// - label: 메뉴 글자(2~5낱말)
// - menu: 메뉴에 보일지. 검토 화면처럼 문서 행에서 여는 화면은 false
// - params: 주소 쿼리에 함께 남길 값 이름(예: documentId). 새로고침에도 남는다
// - guide: 처음 안내 덧그림과 안내 섹션에서 쓰는 화면 이름(guideSteps.js의 열쇠)
// - load: 섹션 컴포넌트를 불러오는 함수. 없으면 AdminDashboardPage 안에서 그린다
export const ADMIN_SECTIONS = [
  { id: 'dashboard', label: '대시보드', menu: true },
  { id: 'documents', label: '문서', menu: true, guide: 'documents' },
  { id: 'review', label: '검토', menu: false, params: ['documentId'], guide: 'review', load: () => import('./review/ReviewSection.jsx') },
  {
    id: 'groups',
    label: '묶음',
    menu: true,
    params: ['groupKey'],
    guide: 'groups',
    load: () => import('./groups/GroupsSection.jsx'),
  },
  { id: 'prompt', label: '프롬프트', menu: true },
  { id: 'unanswered', label: '못 답한 질문', menu: true },
  {
    id: 'guide',
    label: '안내',
    menu: true,
    params: ['screen'],
    load: () => import('./guide/GuideSection.jsx'),
  },
]

export const DEFAULT_SECTION_ID = 'dashboard'

export function findSection(id) {
  return ADMIN_SECTIONS.find((section) => section.id === id) ?? null
}

export function menuSections() {
  return ADMIN_SECTIONS.filter((section) => section.menu)
}

// 주소 쿼리(?section=review&documentId=912)를 { sectionId, params }로 읽는다.
// 모르는 섹션이면 기본 섹션으로, 섹션에 없는 값 이름은 버린다.
export function readSectionQuery(search) {
  const query = new URLSearchParams(search ?? '')
  const section = findSection(query.get('section')) ?? findSection(DEFAULT_SECTION_ID)
  const params = {}
  for (const name of section.params ?? []) {
    const value = query.get(name)
    if (value != null && value !== '') {
      params[name] = value
    }
  }
  return { sectionId: section.id, params }
}

// { sectionId, params }를 주소 쿼리 글자로 만든다. 기본 섹션은 빈 글자(/admin 그대로).
export function buildSectionQuery(sectionId, params = {}) {
  const section = findSection(sectionId) ?? findSection(DEFAULT_SECTION_ID)
  const query = new URLSearchParams()
  if (section.id !== DEFAULT_SECTION_ID) {
    query.set('section', section.id)
  }
  for (const name of section.params ?? []) {
    const value = params[name]
    if (value != null && value !== '') {
      query.set(name, String(value))
    }
  }
  const text = query.toString()
  return text ? `?${text}` : ''
}
