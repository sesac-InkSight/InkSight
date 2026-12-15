"use client";

import StatusPage from "@/components/StatusPage";

// 화면을 그리다 예상치 못한 오류가 나면 500 안내 화면을 보여 준다. "다시 시도"는 오류 난 화면을 다시 그린다.
export default function GlobalError({ reset }) {
  return <StatusPage code={500} onRetry={reset} />;
}
