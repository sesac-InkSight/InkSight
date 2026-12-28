"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "./Board.module.css";

const MENU = [
  { href: "/admin/inquiries", label: "문의 관리" },
  { href: "/admin/notices", label: "공지 관리" },
  { href: "/admin/ai", label: "AI 정확도" },
  { href: "/admin/usage", label: "AI 사용량" },
  { href: "/admin/users", label: "관리자 계정" },
  { href: "/admin/list", label: "사용자 리스트" },
  { href: "/admin/audit", label: "감사 기록" },
];

// 관리자 화면 틀. 로그인하지 않았으면 로그인 화면으로 보낸다.
export default function AdminFrame({ children, centered = false }) {
  const router = useRouter();
  const path = usePathname();
  const toast = useToast();
  const [me, setMe] = useState(null);
  const [reloading, setReloading] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    api
      .me()
      .then((m) => (m.loggedIn ? setMe(m) : router.replace("/admin/login")))
      .catch((e) => setError(e.message));
  }, [router]);

  const logout = async () => {
    try {
      await api.logout();
      router.replace("/admin/login");
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const reload = async () => {
    setReloading(true);
    try {
      const status = await api.reloadReference();
      const missing = Object.keys(status).filter((k) => !status[k]);
      if (missing.length) toast(`참고 자료를 다시 읽었지만 없는 파일이 있습니다: ${missing.join(", ")}`, "error");
      else toast("참고 자료를 다시 읽었습니다.");
    } catch (e) {
      toast(e.message, "error");
    } finally {
      setReloading(false);
    }
  };

  if (!me)
    return (
      <>
        <TopBar />
        {error && (
          <main id="main" className="wrap">
            <div className="error" role="alert">{error}</div>
            <button type="button" className="btn pri sm" onClick={() => window.location.reload()}>
              다시 시도
            </button>
          </main>
        )}
      </>
    );
  return (
    <>
      <TopBar>
        <span className="ex">
          관리자 <b>{me.loginId}</b>
        </span>
        <button className="btn sm" onClick={reload} disabled={reloading}>
          {reloading ? "읽는 중…" : "자료 다시 읽기"}
        </button>
        <Link href="/admin/password" className="btn sm">
          비밀번호 변경
        </Link>
        <button className="btn sm" onClick={logout}>
          로그아웃
        </button>
      </TopBar>
      <main id="main" className="wrap">
        <nav className={styles.nav} aria-label="관리자 메뉴" style={centered ? { justifyContent: "center" } : undefined}>
          {MENU.map((m) => (
            <Link
              key={m.href}
              href={m.href}
              className={`btn sm ${path === m.href ? styles.on : ""}`}
              aria-current={path === m.href ? "page" : undefined}
            >
              {m.label}
            </Link>
          ))}
        </nav>
        {children}
      </main>
    </>
  );
}
