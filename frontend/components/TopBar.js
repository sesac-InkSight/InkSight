"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import Logo from "./Logo";
import { useToast } from "./Toast";
import { api } from "@/lib/api";
import styles from "./TopBar.module.css";

// 상단 막대. 왼쪽에 InkSight 로고, 오른쪽에 임상심리사 로그인 상태.
export default function TopBar({ client, children, showListLink = true }) {
  const toast = useToast();
  const [me, setMe] = useState(null);
  const [admin, setAdmin] = useState(false); // 관리자로 로그인해 있으면 로그인·회원가입 버튼을 보이지 않는다

  useEffect(() => {
    api
      .accountMe()
      .then(setMe)
      .catch(() => setMe({ loggedIn: false }));
    api
      .me()
      .then((m) => setAdmin(!!m.loggedIn))
      .catch(() => {});
  }, []);

  const logout = async () => {
    try {
      await api.accountLogout();
      setMe({ loggedIn: false });
      toast("로그아웃했습니다.");
    } catch (err) {
      toast(err.message, "error");
    }
  };

  return (
    <header className={styles.top}>
      <Link href="/" className={styles.logo} aria-label="InkSight 처음 화면">
        <Logo />
      </Link>
      {client && (
        <span>
          내담자 <b>{client}</b>
        </span>
      )}
      <span className="sp" />
      {children}
      {showListLink && (
        <Link href="/" className="btn sm">
          내담자 리스트
        </Link>
      )}
      <nav className={styles.links}>
        <Link href="/notices">공지사항</Link>
        <Link href="/admin">관리자</Link>
      </nav>
      {me && !(admin && !me.loggedIn) && (
        <div className={styles.account}>
          {me.loggedIn ? (
            <>
              <Link href="/account/password" className={styles.email} title="비밀번호 변경">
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
