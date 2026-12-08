import assert from 'node:assert/strict'
import { test } from 'node:test'
import { generationNote, isTruncated } from './generationNote.js'

test('출력 상한에 걸린 답은 토큰 수와 함께 끊김을 알린다', () => {
  const trace = {
    generation: { done_reason: 'length', eval_count: 512, prompt_eval_count: 9061 },
    model: { num_predict: 512 },
  }
  assert.equal(isTruncated(trace), true)
  assert.equal(generationNote(trace), '생성 512토큰, 프롬프트 9,061토큰, 출력 상한 512토큰에서 끊김')
})

test('제대로 끝난 답은 토큰 수만 보인다', () => {
  const trace = { generation: { done_reason: 'stop', eval_count: 86, prompt_eval_count: 6023 } }
  assert.equal(isTruncated(trace), false)
  assert.equal(generationNote(trace), '생성 86토큰, 프롬프트 6,023토큰')
})

test('종료 정보가 없는 기록은 아무것도 보이지 않는다', () => {
  assert.equal(generationNote({ prompt: 'P' }), '')
  assert.equal(generationNote(null), '')
  assert.equal(isTruncated(undefined), false)
})
