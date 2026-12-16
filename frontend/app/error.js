"use client";

import StatusPage from "@/components/StatusPage";

// 화면을 그리다 예상치 못한 오류가 나면 500 안내 화면을 보여 준다. "다시 시도"는 오류 난 화면을 다시 그린다.
// 오류 경계는 metadata를 내보낼 수 없어, 색인 제외 태그를 직접 넣는다(React가 head로 옮긴다).
export default function GlobalError({ reset }) {
  return (
    <>
      <meta name="robots" content="noindex, nofollow" />
      <StatusPage code={500} onRetry={reset} />
    </>
  );
}
