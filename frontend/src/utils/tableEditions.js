// 답에 붙은 표의 다른 해 판(docs/project/챗봇-답변-형식.md §3 '다른 해 판 고르기')

/** 표 하나(문서 번호와 표 번호)를 가리키는 값. 판을 견주고 받은 판을 기억하는 데 쓴다. */
export function editionKey({ documentId, tableNumber }) {
  return `${documentId}/${tableNumber}`
}

function referenceKey(reference) {
  return `${reference.title}\n${reference.url ?? ''}`
}

/**
 * 판을 바꾸면 참고한 문서도 고른 판의 문서로 바꾼다. 자리는 처음 문서의 자리이고 같은 문서는 한 번만 둔다.
 * 처음 문서를 다른 표가 그대로 보이고 있으면 그 문서도 남긴다.
 *
 * @param {object[]} references 서버가 준 참고한 문서
 * @param {object[]} tables 서버가 준 표(처음 보인 판)
 * @param {object[]} shownTables 지금 보이는 판(tables와 같은 순서)
 * @returns {object[]}
 */
export function shownReferences(references, tables, shownTables) {
  const replacements = new Map()
  tables.forEach((table, index) => {
    if (!table.reference) return
    const shown = shownTables[index]?.reference ?? table.reference
    const key = referenceKey(table.reference)
    replacements.set(key, [...(replacements.get(key) ?? []), shown])
  })

  const replaced = references.flatMap((reference) => replacements.get(referenceKey(reference)) ?? [reference])
  return [...new Map(replaced.map((reference) => [referenceKey(reference), reference])).values()]
}
