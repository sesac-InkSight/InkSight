"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { api } from "@/lib/api";

// 안내 화면 아래 버튼들. 코드에 따라 로그인이나 다시 시도 버튼이 앞에 붙는다.
export default function StatusActions({ action, onRetry }) {
  const router = useRouter();
  const block = { display: "block", textAlign: "center", marginTop: 8 };

  // 이미 관리자로 로그인했는데 권한이 모자라 온 경우: /admin/login은 곧바로 되돌려 보내므로, 로그아웃한 뒤 로그인 화면으로 보낸다.
  const [adminIn, setAdminIn] = useState(false);
  useEffect(() => {
    if (action !== "admin") return;
    api
      .me()
      .then((m) => setAdminIn(!!m.loggedIn))
      .catch(() => {});
  }, [action]);
  // 새 탭이나 주소 직접 입력으로 열어 돌아갈 이전 화면이 없으면 처음 화면으로 보낸다.
  const goBack = () => (window.history.length > 1 ? router.back() : router.push("/"));
  const switchAdmin = async () => {
    try {
      await api.logout();
    } catch {}
    router.push("/admin/login");
  };
  return (
    <>
      {action === "login" && (
        <Link href="/login" className="btn pri" style={block}>
          로그인하기
        </Link>
      )}
      {action === "admin" &&
        (adminIn ? (
          <button type="button" className="btn pri" style={{ ...block, width: "100%" }} onClick={switchAdmin}>
            로그아웃하고 다른 관리자 계정으로 로그인
          </button>
        ) : (
          <Link href="/admin/login" className="btn pri" style={block}>
            관리자 로그인
          </Link>
        ))}
      {action === "retry" && (
        <button type="button" className="btn pri" style={{ ...block, width: "100%" }} onClick={() => (onRetry ? onRetry() : goBack())}>
          {onRetry ? "다시 시도" : "이전 화면에서 다시 시도"}
        </button>
      )}
      <Link href="/" className={`btn ${action ? "" : "pri"}`} style={block}>
        처음 화면으로
      </Link>
      {!action && (
        <button type="button" className="btn" style={{ ...block, width: "100%" }} onClick={() => goBack()}>
          이전 화면으로
        </button>
      )}
    </>
  );
}
