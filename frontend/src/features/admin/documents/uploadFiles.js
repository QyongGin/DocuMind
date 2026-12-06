// 업로드 형식과 표시 도우미. 문서 관리 화면과 안내 섹션이 함께 쓴다.

// 업로드 허용 형식. 백엔드 DocumentFileType, AI 서버 ALLOWED_EXTENSIONS와 같게 유지한다
export const UPLOAD_EXTENSIONS = ['pdf', 'hwp', 'hwpx', 'docx', 'pptx', 'xlsx', 'html', 'htm']
export const UPLOAD_ACCEPT = UPLOAD_EXTENSIONS.map((extension) => `.${extension}`).join(',')
export const UPLOAD_FORMAT_LABEL = 'PDF, HWP, HWPX, DOCX, PPTX, XLSX, HTML'
// 한컴 HWP 공개 문서 사용 조건: 제품 화면·설명서·도움말·소스에 이 문구를 적는다
export const HWP_SPEC_NOTICE = '본 제품은 한컴의 HWP 문서 파일(.hwp) 공개 문서를 참고하여 개발하였습니다.'

export const EMPTY_UPLOAD_SOURCE = { sourceUrl: '', sourcePostedAt: '', academicYear: '' }

export function hasUploadExtension(file) {
  const name = file?.name ?? ''
  const dotIndex = name.lastIndexOf('.')
  if (dotIndex < 0) return false
  return UPLOAD_EXTENSIONS.includes(name.slice(dotIndex + 1).toLowerCase())
}

export function formatFileSize(size) {
  if (!Number.isFinite(size) || size <= 0) return '-'
  if (size < 1024 * 1024) return `${Math.round(size / 1024)}KB`
  return `${(size / 1024 / 1024).toFixed(1)}MB`
}

export function formatDate(value) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '-'
  return new Intl.DateTimeFormat('ko-KR', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(date)
}
