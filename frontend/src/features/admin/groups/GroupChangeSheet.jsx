// 묶음 작업의 입력 시트(명세 9-4절 grpm-5). 값을 받아 요청 본문을 만들고 「미리 보기」로 넘긴다.
// API를 부르지 않는다. 대표 문서(PRIMARY)는 라디오에서 곧바로 미리 보기로 가므로 여기에 없다.
import { useId, useState } from 'react'
import { SheetFrame } from '../preview/PreviewSheet.jsx'
import {
  buildMergeChange,
  buildMoveChange,
  buildRenameChange,
  buildSplitChange,
  buildYearChange,
  CHANGE_SHEET_TITLES,
  groupChangeProblem,
} from './groupChanges.js'

function initialValues(type, { groupKey, documents }) {
  switch (type) {
    case 'YEAR':
      return { academicYear: documents[0]?.academicYear ?? '' }
    case 'MERGE':
      return { fromGroupKeys: [], toGroupKey: groupKey }
    case 'RENAME':
      return { newGroupKey: groupKey }
    default:
      return { name: '', leaveGroup: false }
  }
}

function buildChange(type, values, { groupKey, documents }) {
  const documentIds = documents.map((document) => document.documentId)
  switch (type) {
    case 'MOVE':
      return buildMoveChange({ documentIds, toGroupKey: values.leaveGroup ? null : values.name })
    case 'SPLIT':
      return buildSplitChange({ groupKey, documentIds, newGroupKey: values.name })
    case 'YEAR':
      return buildYearChange({ documentId: documentIds[0], academicYear: values.academicYear })
    case 'MERGE':
      return buildMergeChange({ fromGroupKeys: [...values.fromGroupKeys, groupKey], toGroupKey: values.toGroupKey })
    case 'RENAME':
      return buildRenameChange({ groupKey, newGroupKey: values.newGroupKey })
    default:
      return null
  }
}

// type: MOVE, SPLIT, YEAR, MERGE, RENAME. documents: 고른 문서들, groupKeys: 다른 묶음 이름(고르기와 겹침 검사)
export function GroupChangeSheet({ type, groupKey, documents = [], groupKeys = [], onPreview, onClose }) {
  const [values, setValues] = useState(() => initialValues(type, { groupKey, documents }))
  const [problem, setProblem] = useState('')
  const listId = useId()
  const otherGroupKeys = groupKeys.filter((key) => key !== groupKey)

  const update = (patch) => {
    setProblem('')
    setValues((current) => ({ ...current, ...patch }))
  }

  const submit = (event) => {
    event.preventDefault()
    // 빈 이름은 「묶음에서 빼기」를 고른 때만 null로 보낸다
    if (type === 'MOVE' && !values.leaveGroup && !values.name.trim()) {
      setProblem('옮길 묶음 이름을 넣어 주세요.')
      return
    }
    const change = buildChange(type, values, { groupKey, documents })
    const found = groupChangeProblem(change, { existingGroupKeys: [...otherGroupKeys, groupKey] })
    if (found) {
      setProblem(found)
      return
    }
    onPreview(change)
  }

  const footer = (
    <>
      <button type="button" className="sheet-button" onClick={onClose}>닫기</button>
      <button type="submit" form={`${listId}-form`} className="sheet-button sheet-button--primary">미리 보기</button>
    </>
  )

  return (
    <SheetFrame titleId={`${listId}-title`} title={CHANGE_SHEET_TITLES[type]} onClose={onClose} footer={footer}>
      <form id={`${listId}-form`} onSubmit={submit} noValidate>
        {documents.length > 0 && (type === 'MOVE' || type === 'SPLIT' || type === 'YEAR') && (
          <p className="sheet-hint">{documents.length === 1 ? documents[0].originalName : `문서 ${documents.length}개`}</p>
        )}

        {(type === 'MOVE' || type === 'SPLIT') && (
          <>
            <label className="sheet-field">
              {type === 'MOVE' ? '옮길 묶음 이름' : '새 묶음 이름'}
              <input
                type="text"
                value={values.name}
                list={type === 'MOVE' ? `${listId}-groups` : undefined}
                onChange={(event) => update({ name: event.target.value })}
                disabled={values.leaveGroup}
                maxLength={220}
              />
            </label>
            {type === 'MOVE' && (
              <>
                <datalist id={`${listId}-groups`}>
                  {otherGroupKeys.map((key) => <option key={key} value={key} />)}
                </datalist>
                <label className="sheet-check">
                  <input
                    type="checkbox"
                    checked={values.leaveGroup}
                    onChange={(event) => update({ leaveGroup: event.target.checked })}
                  />
                  묶음에서 빼기
                </label>
              </>
            )}
          </>
        )}

        {type === 'YEAR' && (
          <label className="sheet-field">
            학년도
            <input
              type="number"
              inputMode="numeric"
              value={values.academicYear}
              onChange={(event) => update({ academicYear: event.target.value })}
              placeholder="예: 2025"
            />
            <span className="sheet-hint">비우면 학년도를 지워요.</span>
          </label>
        )}

        {type === 'MERGE' && (
          <>
            <fieldset className="sheet-choices">
              <legend>합칠 묶음</legend>
              {otherGroupKeys.length === 0 && <p className="sheet-hint">다른 묶음이 없어요.</p>}
              {otherGroupKeys.map((key) => (
                <label key={key} className="sheet-check">
                  <input
                    type="checkbox"
                    checked={values.fromGroupKeys.includes(key)}
                    onChange={(event) => update({
                      fromGroupKeys: event.target.checked
                        ? [...values.fromGroupKeys, key]
                        : values.fromGroupKeys.filter((item) => item !== key),
                    })}
                  />
                  {key}
                </label>
              ))}
            </fieldset>
            <label className="sheet-field">
              합친 묶음 이름
              <input
                type="text"
                value={values.toGroupKey}
                onChange={(event) => update({ toGroupKey: event.target.value })}
                maxLength={220}
              />
            </label>
          </>
        )}

        {type === 'RENAME' && (
          <label className="sheet-field">
            새 이름
            <input
              type="text"
              value={values.newGroupKey}
              onChange={(event) => update({ newGroupKey: event.target.value })}
              maxLength={220}
            />
          </label>
        )}

        {problem && <p className="sheet-state sheet-state--error" role="alert">{problem}</p>}
      </form>
    </SheetFrame>
  )
}
