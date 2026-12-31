import { NextResponse } from "next/server";
import { contentSecurityPolicy } from "@/lib/csp";

// 화면을 열 때마다 새 번호(nonce)를 만들어 CSP 머리말에 넣는다. Next.js가 같은 번호를 자기 스크립트에 붙이므로
// 우리 스크립트만 실행되고, 누가 끼워 넣은 스크립트는 번호가 없어 브라우저가 막는다.
export function middleware(request) {
  const nonce = btoa(crypto.randomUUID());
  const csp = contentSecurityPolicy(nonce);
  const headers = new Headers(request.headers);
  headers.set("Content-Security-Policy", csp); // Next.js가 여기서 번호를 읽는다
  const response = NextResponse.next({ request: { headers } });
  response.headers.set("Content-Security-Policy", csp);
  return response;
}

// 스크립트를 실행하는 것은 화면(HTML)뿐이라 파일(_next, 그림, 글꼴)은 건너뛴다
export const config = { matcher: ["/((?!_next/|guide/|fonts/|icon\\.svg).*)"] };
