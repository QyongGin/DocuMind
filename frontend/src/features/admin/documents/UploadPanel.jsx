// 문서 올리기 영역(명세 9-2절 doc-2). 상태는 AdminDashboardPage가 들고, 이 컴포넌트는 그리기만 한다.
// 안내 섹션은 같은 컴포넌트를 빈 값으로 그린다.
import {
  EMPTY_UPLOAD_SOURCE,
  formatFileSize,
  HWP_SPEC_NOTICE,
  UPLOAD_ACCEPT,
  UPLOAD_FORMAT_LABEL,
} from './uploadFiles.js'

const noop = () => {}

export function UploadPanel({
  fileInputRef = null,
  selectedFile = null,
  categories = [],
  categoryId = '',
  onCategoryIdChange = noop,
  source = EMPTY_UPLOAD_SOURCE,
  onSourceChange = noop,
  isUploading = false,
  isDragActive = false,
  dragHandlers = {},
  onFileChange = noop,
  onSubmit = (event) => event.preventDefault(),
}) {
  const setSourceField = (name) => (event) => onSourceChange({ ...source, [name]: event.target.value })

  return (
    <form className="upload-panel" onSubmit={onSubmit} data-guide="doc-2">
      <label
        className={[
          'upload-drop',
          isDragActive ? 'upload-drop--active' : '',
          isUploading ? 'upload-drop--disabled' : '',
        ].filter(Boolean).join(' ')}
        {...dragHandlers}
      >
        <input
          ref={fileInputRef}
          type="file"
          accept={UPLOAD_ACCEPT}
          onChange={onFileChange}
          disabled={isUploading}
        />
        <span>{selectedFile ? selectedFile.name : `${UPLOAD_FORMAT_LABEL} 업로드`}</span>
        <small>{selectedFile ? formatFileSize(selectedFile.size) : '학교 안내 문서를 추가합니다.'}</small>
      </label>
      <label className="upload-category">
        문서 카테고리
        <select value={categoryId} onChange={(event) => onCategoryIdChange(event.target.value)} disabled={isUploading}>
          <option value="">미분류</option>
          {categories.map((category) => (
            <option key={category.id} value={category.id}>
              {category.name}
            </option>
          ))}
        </select>
      </label>
      <details className="upload-more">
        <summary>추가 정보 (선택)</summary>
        <label className="upload-category">
          원래 주소
          <input
            type="url"
            value={source.sourceUrl}
            onChange={setSourceField('sourceUrl')}
            placeholder="https://"
            disabled={isUploading}
          />
        </label>
        <label className="upload-category">
          게시일
          <input
            type="date"
            value={source.sourcePostedAt}
            onChange={setSourceField('sourcePostedAt')}
            disabled={isUploading}
          />
        </label>
        <label className="upload-category">
          학년도
          <input
            type="number"
            min="1990"
            max="2100"
            value={source.academicYear}
            onChange={setSourceField('academicYear')}
            placeholder="예: 2026"
            disabled={isUploading}
          />
        </label>
      </details>
      <button type="submit" className="admin-primary-button" disabled={!selectedFile || isUploading}>
        {isUploading ? '업로드 중' : '업로드'}
      </button>
      <p className="upload-notice">{HWP_SPEC_NOTICE}</p>
    </form>
  )
}
