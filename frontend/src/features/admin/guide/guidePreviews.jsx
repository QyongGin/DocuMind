// 안내 섹션에서 화면마다 그릴 실제 컴포넌트(예시 데이터). 화면 하나가 한 줄이다.
// 검토, 표 주석, 묶음 관리 화면이 생기면 여기에 한 줄씩 더한다(guideSteps.js의 번호 설명과 함께).
import { DocumentsView } from '../documents/DocumentsView.jsx'
import { SAMPLE_CATEGORIES, SAMPLE_DOCUMENTS } from './guideSamples.js'

export const GUIDE_PREVIEWS = {
  documents: () => <DocumentsView documents={SAMPLE_DOCUMENTS} categories={SAMPLE_CATEGORIES} canReview />,
}
