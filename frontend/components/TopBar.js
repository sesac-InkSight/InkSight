"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import Logo from "./Logo";
import { useToast } from "./Toast";
import { api } from "@/lib/api";
import styles from "./TopBar.module.css";

// 상단 막대. 왼쪽에 InkSight 로고, 오른쪽에 임상심리사 로그인 상태.
export default function TopBar({ client, children, showListLink = true, logoutWarning }) {
  const toast = useToast();
  const [me, setMe] = useState(null);
  const pathname = usePathname();
  const router = useRouter();
  const [admin, setAdmin] = useState(null); // 관리자로 로그인해 있으면 로그인·회원가입 대신 관리자 아이디와 로그아웃을 보인다

  useEffect(() => {
    api
      .accountMe()
      .then(setMe)
      .catch(() => setMe({ loggedIn: false }));
    api
      .me()
      .then((m) => setAdmin(m.loggedIn ? m : null))
      .catch(() => {});
  }, []);

  const logout = async () => {
    if (logoutWarning && !window.confirm(logoutWarning)) return;
    try {
      await api.accountLogout();
      setMe({ loggedIn: false });
      toast("로그아웃했습니다.");
      router.replace("/notices");
    } catch (err) {
      toast(err.message, "error");
    }
  };

  const adminLogout = async () => {
    if (logoutWarning && !window.confirm(logoutWarning)) return;
    try {
      await api.logout();
      setAdmin(null);
      toast("로그아웃했습니다.");
      router.replace("/admin/login");
    } catch (err) {
      toast(err.message, "error");
    }
  };

  // 관리자 화면(/admin)은 AdminFrame이 아이디와 로그아웃을 이미 넣으므로 여기서는 그 밖의 화면에서만 보인다
  const adminHere = admin && !me?.loggedIn && !pathname.startsWith("/admin");

  return (
    <header className={styles.top}>
      <Link href="/notices" className={styles.logo} aria-label="InkSight 처음 화면">
        <Logo />
      </Link>
      {client && (
        <span>
          내담자 <b>{client}</b>
        </span>
      )}
      <span className="sp" />
      {children}
      {showListLink && (me?.loggedIn || admin) && (
        <Link href="/" className="btn sm">
          내담자 리스트
        </Link>
      )}
      <nav className={styles.links}>
        <Link href="/notices">공지사항</Link>
        {/* /admin은 서버에서 /admin/inquiries로 보내는 주소다. 이미 그 화면에서 누르면 Next가 "Rendered more hooks" 오류를 내서 바로 가리킨다 */}
        {admin?.loggedIn && <Link href="/admin/inquiries">관리자</Link>}
      </nav>
      {adminHere && (
        <div className={styles.account}>
          <span className="ex">
            관리자 <b>{admin.loginId}</b>
          </span>
          <Link href="/admin/password" className="btn sm">
            비밀번호 변경
          </Link>
          <button type="button" className="btn sm" onClick={adminLogout}>
            로그아웃
          </button>
        </div>
      )}
      {me && !admin && (
        <div className={styles.account}>
          {me.loggedIn ? (
            <>
              <Link href="/account" className={styles.email} title="마이페이지">
                {me.email}
              </Link>
              <button type="button" className="btn sm" onClick={logout}>
                로그아웃
              </button>
            </>
          ) : (
            <>
              <Link href="/login" className="btn sm">
                로그인
              </Link>
              <Link href="/signup" className="btn sm pri">
                회원가입
              </Link>
            </>
          )}
        </div>
      )}
    </header>
  );
}
