// 화면에서 무엇을 불러오고 실행할 수 있는지 정한다. 바깥 주소의 스크립트·그림·글꼴을 새로 쓰려면 여기에 더해야 한다.
export function contentSecurityPolicy(nonce, { api = process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080", dev = process.env.NODE_ENV === "development" } = {}) {
  const apiOrigin = new URL(api).origin; // 개발할 때는 백엔드 주소(8080)가 화면 주소(3000)와 다르다
  return [
    "default-src 'self'",
    // strict-dynamic: 번호가 붙은 스크립트가 불러온 스크립트도 허용한다. 개발 서버는 오류를 보여 주려고 eval을 쓴다
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${dev ? " 'unsafe-eval'" : ""}`,
    "style-src 'self' 'unsafe-inline'", // 화면 코드가 style={{ }}을 쓴다
    `img-src 'self' data: blob: ${apiOrigin}`,
    "font-src 'self'",
    `connect-src 'self' ${apiOrigin}`,
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "frame-ancestors 'none'",
  ].join("; ");
}
