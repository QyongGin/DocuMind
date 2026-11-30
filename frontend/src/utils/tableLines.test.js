import assert from 'node:assert/strict'
import test from 'node:test'
import { parseTable } from './tableLines.js'

// 데이터는 지어낸 학교(가나대학)다

test('raw: 양 끝 막대와 구분 줄을 떼고 머리글과 본문을 나눈다', () => {
  const header = ['|계열|학과|등록금|', '|---|:---:|---|']
  const table = { shape: 'raw', header, lines: [...header, '|공학|기계과|380만원|', '| 자연 | 화학과 | |'] }

  assert.deepEqual(parseTable(table), {
    headerRows: [['계열', '학과', '등록금']],
    bodyRows: [
      ['공학', '기계과', '380만원'],
      ['자연', '화학과', ''],
    ],
  })
})

test('raw: 칸 안의 막대와 줄바꿈 표시를 풀고, 굵은 글씨 표시만 떼고 범례 기호는 남긴다', () => {
  const header = ['|구분|내용|', '|---|---|']
  const table = { shape: 'raw', header, lines: [...header, '|**합계**|가\\|나<br>다|', '|기계과|10**|'] }

  assert.deepEqual(parseTable(table).bodyRows, [
    ['합계', '가|나\n다'],
    ['기계과', '10**'],
  ])
})

test('odl: 구분 줄이 없고 머리글 줄 수는 header의 줄 수다', () => {
  const header = ['학과 | 수시 | 수시', '학과 | 1차 | 2차']
  const table = { shape: 'odl', header, lines: [...header, '기계과 | 5.2 | 3.1', '화학과 | 2.0 | '] }

  assert.deepEqual(parseTable(table), {
    headerRows: [
      ['학과', '수시', '수시'],
      ['학과', '1차', '2차'],
    ],
    bodyRows: [
      ['기계과', '5.2', '3.1'],
      ['화학과', '2.0', ''],
    ],
  })
})

test('odl: 앞뒤나 가운데 빈 칸의 자리가 밀리지 않고, 붙은 막대는 칸 글이다', () => {
  const table = { shape: 'odl', header: [], lines: ['가 | 나 | 다', '| 나 | 다', '가 |  |', '가|나 |  | 다'] }

  assert.deepEqual(parseTable(table).bodyRows, [
    ['가', '나', '다'],
    ['', '나', '다'],
    ['가', '', ''],
    ['가|나', '', '다'],
  ])
})

test('칸 수가 모자란 행은 빈 칸을 채우고, 줄이 없으면 빈 표다', () => {
  const header = ['|구분|내용|비고|', '|---|---|---|']
  assert.deepEqual(parseTable({ shape: 'raw', header, lines: [...header, '|합계|'] }).bodyRows, [['합계', '', '']])
  assert.deepEqual(parseTable({ shape: 'raw', header: null, lines: null }), { headerRows: [], bodyRows: [] })
})
