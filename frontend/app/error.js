"use client";

import StatusPage from "@/components/StatusPage";

// 화면을 그리다 예상치 못한 오류가 나면 500 안내 화면을 보여 준다.
export default function GlobalError() {
  return <StatusPage code={500} />;
}
