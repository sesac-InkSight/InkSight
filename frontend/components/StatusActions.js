"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";

// 안내 화면 아래 버튼들. 코드에 따라 로그인이나 다시 시도 버튼이 앞에 붙는다.
export default function StatusActions({ action, onRetry }) {
  const router = useRouter();
  const block = { display: "block", textAlign: "center", marginTop: 8 };
  return (
    <>
      {action === "login" && (
        <Link href="/login" className="btn pri" style={block}>
          로그인하기
        </Link>
      )}
      {action === "retry" && (
        <button type="button" className="btn pri" style={{ ...block, width: "100%" }} onClick={() => (onRetry ? onRetry() : router.back())}>
          {onRetry ? "다시 시도" : "이전 화면에서 다시 시도"}
        </button>
      )}
      <Link href="/" className={`btn ${action ? "" : "pri"}`} style={block}>
        처음 화면으로
      </Link>
      {!action && (
        <button type="button" className="btn" style={{ ...block, width: "100%" }} onClick={() => router.back()}>
          이전 화면으로
        </button>
      )}
    </>
  );
}
