import { useState } from 'react'
import { getAnswerTable } from '../../services/answerTableApi.js'
import { editionKey, shownReferences } from '../../utils/tableEditions.js'
import { AnswerTables } from './AnswerTables.jsx'
import { ReferenceList } from './ReferenceList.jsx'
import { RefusalGuidance } from './RefusalGuidance.jsx'

/**
 * 답 아래의 표, 거절 안내, 참고한 문서. 표의 판을 바꾸면 참고한 문서도 그 판의 문서로 바꾼다.
 * 답마다 key를 달리해 고른 판이 다른 답으로 넘어가지 않게 한다.
 *
 * @param {{ messageId: number, tables: object[], guidance: object, references: object[], getRequestOptions: Function }} props
 *   getRequestOptions는 요청할 때의 로그인 여부와 세션 키를 준다
 */
export function AnswerEvidence({ messageId, tables, guidance, references, getRequestOptions }) {
  // 받은 판을 기억해 해를 오가도 다시 부르지 않는다
  const [receivedTables, setReceivedTables] = useState({})
  const [selectedKeys, setSelectedKeys] = useState({})
  const shownTables = tables.map((table, index) => receivedTables[selectedKeys[index]] ?? table)

  const selectEdition = async (index, edition, isCurrent) => {
    const key = editionKey(edition)
    const initial = tables[index]
    if (key !== editionKey(initial) && !receivedTables[key]) {
      const received = await getAnswerTable(messageId, edition, getRequestOptions())
      if (!received) throw new Error('표를 불러오지 못했습니다.')
      setReceivedTables((previous) => ({ ...previous, [key]: received }))
    }
    if (isCurrent()) {
      setSelectedKeys((previous) => ({ ...previous, [index]: key }))
    }
  }

  return (
    <>
      <AnswerTables tables={tables} shownTables={shownTables} onSelectEdition={selectEdition} />
      <RefusalGuidance guidance={guidance} />
      <ReferenceList references={shownReferences(references, tables, shownTables)} />
    </>
  )
}
