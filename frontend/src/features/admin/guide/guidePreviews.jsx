// 안내 섹션에서 화면마다 그릴 실제 컴포넌트(예시 데이터). 화면 하나가 한 줄이다.
// 화면을 더하면 여기에 한 줄, guideSteps.js에 번호 설명, guideCoverage.test.js에 컴포넌트 파일을 함께 더한다.
import { DocumentsView } from '../documents/DocumentsView.jsx'
import { GroupDetailView, GroupListView } from '../groups/GroupsView.jsx'
import { PreviewSheet } from '../preview/PreviewSheet.jsx'
import { ChecksTab } from '../review/ChecksTab.jsx'
import { NotesTab } from '../review/NotesTab.jsx'
import { ReviewView } from '../review/ReviewView.jsx'
import { CHECK_ITEMS } from '../review/reviewChecks.js'
import { draftFromReview } from '../review/reviewDraft.js'
import {
  SAMPLE_CATEGORIES,
  SAMPLE_CHECK_RUN,
  SAMPLE_DOCUMENT_NAMES,
  SAMPLE_DOCUMENTS,
  SAMPLE_GROUP_CHANGES,
  SAMPLE_GROUP_DETAIL,
  SAMPLE_GROUPS,
  SAMPLE_KNOWN_DOCUMENTS,
  SAMPLE_PREVIEW,
  SAMPLE_REVIEW,
} from './guideSamples.js'

const SAMPLE_DRAFT = draftFromReview(SAMPLE_REVIEW)
const ALL_CHECK_ITEMS = CHECK_ITEMS.map((item) => item.id)

export const GUIDE_PREVIEWS = {
  documents: () => <DocumentsView documents={SAMPLE_DOCUMENTS} categories={SAMPLE_CATEGORIES} canReview />,
  // 표 주석 탭은 내용이 있어야 탭 글자가 보이므로 빈 자리를 넘긴다
  review: () => (
    <ReviewView
      data={SAMPLE_REVIEW}
      draft={SAMPLE_DRAFT}
      tab="group"
      notesTab={<span />}
      groupTab={{ known: SAMPLE_KNOWN_DOCUMENTS }}
    />
  ),
  notes: () => <NotesTab tables={SAMPLE_REVIEW.tables} notes={SAMPLE_DRAFT.notes} />,
  checks: () => (
    <ChecksTab groupKey={SAMPLE_DRAFT.groupKey} scope="GROUP" items={ALL_CHECK_ITEMS} run={SAMPLE_CHECK_RUN} />
  ),
  // 목록과 상세를 위아래로 그린다(화면 폭과 상관없이 여섯 번호가 다 보이게)
  groups: () => (
    <div className="admin-groups grp-guide">
      <GroupListView groups={SAMPLE_GROUPS} activeGroupKey={SAMPLE_GROUP_DETAIL.groupKey} />
      <GroupDetailView detail={SAMPLE_GROUP_DETAIL} changes={SAMPLE_GROUP_CHANGES} />
    </div>
  ),
  preview: () => (
    <PreviewSheet
      inline
      title="2026학년도 대표 문서"
      status="ready"
      preview={SAMPLE_PREVIEW}
      documentNames={SAMPLE_DOCUMENT_NAMES}
    />
  ),
}
