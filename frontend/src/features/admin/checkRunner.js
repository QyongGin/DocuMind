// 검사 하나를 시작하고 끝날 때까지 읽는다(명세 6-5절 17, 18번). 검토 화면의 검사 탭과
// 반영이 끝난 뒤의 검사(backend는 반영 뒤 검사를 스스로 돌리지 않는다)가 함께 쓴다.
import { getCheck, runCheck } from '../../services/adminChecksApi.js'

const POLL_MS = 1000

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

// 끝나면 마지막 결과(status DONE 또는 FAILED), 화면을 떠나 멈추면 null
export async function runCheckToEnd(request, { isAlive = () => true, onProgress, pollMs = POLL_MS } = {}) {
  const started = await runCheck(request)
  for (;;) {
    if (!isAlive()) return null
    const result = await getCheck(started.checkId)
    if (result?.status !== 'RUNNING') return result
    onProgress?.(result)
    await wait(pollMs)
  }
}
