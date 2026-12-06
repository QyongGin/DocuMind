// 처음 안내 덧그림을 본 적이 있는지 기억한다(관리자 문서 등록 기능 명세 9-6절).
// 열쇠: documind.admin.guide.<화면>.v<판> = "seen". 안내 내용이 크게 바뀌면 그 화면의 판을 올린다.
// storage를 받게 해 node --test에서 가짜 저장소로 시험한다. 브라우저에서는 localStorage를 쓴다.

export const GUIDE_VERSIONS = {
  documents: 1,
  review: 1,
  notes: 1,
  groups: 1,
}

const SEEN = 'seen'

export function guideStorageKey(screen) {
  const version = GUIDE_VERSIONS[screen] ?? 1
  return `documind.admin.guide.${screen}.v${version}`
}

function defaultStorage() {
  try {
    return typeof window !== 'undefined' ? window.localStorage : null
  } catch {
    // 사생활 보호 모드처럼 저장소를 막은 브라우저
    return null
  }
}

export function hasSeenGuide(screen, storage = defaultStorage()) {
  if (!storage) return true
  try {
    return storage.getItem(guideStorageKey(screen)) === SEEN
  } catch {
    return true
  }
}

export function markGuideSeen(screen, storage = defaultStorage()) {
  if (!storage) return
  try {
    storage.setItem(guideStorageKey(screen), SEEN)
  } catch {
    // 저장소가 가득 찼거나 막혔으면 다음에 또 보일 뿐이다
  }
}
