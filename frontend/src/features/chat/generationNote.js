// 처리 기록의 생성 종료 정보(#404)를 개발자 정보 한 줄로 만든다.
// Ollama는 출력 상한(num_predict)까지 쓰고 멈추면 종료 이유를 length로 준다. 그 답은 문장 중간에서 끊긴다.
export function isTruncated(trace) {
  return trace?.generation?.done_reason === 'length'
}

// 종료 정보가 없는 기록(이 칸이 생기기 전 답, 답을 만들지 않은 경우)은 빈 문자열
export function generationNote(trace) {
  const generation = trace?.generation
  if (!generation) return ''
  const parts = []
  if (typeof generation.eval_count === 'number') parts.push(`생성 ${generation.eval_count.toLocaleString()}토큰`)
  if (typeof generation.prompt_eval_count === 'number') {
    parts.push(`프롬프트 ${generation.prompt_eval_count.toLocaleString()}토큰`)
  }
  if (isTruncated(trace)) {
    const cap = trace.model?.num_predict
    parts.push(typeof cap === 'number' ? `출력 상한 ${cap.toLocaleString()}토큰에서 끊김` : '출력 상한에서 끊김')
  }
  return parts.join(', ')
}
