"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

// 관리자 로그인. 관리자가 아직 한 명도 없으면 첫 관리자 만들기로 안내한다.
export default function AdminLoginPage() {
  const router = useRouter();
  const [form, setForm] = useState({ loginId: "", password: "" });
  const [signupOpen, setSignupOpen] = useState(false);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .me()
      .then((m) => m.loggedIn && router.replace("/admin/inquiries"))
      .catch(() => {});
    api
      .signupOpen()
      .then((r) => setSignupOpen(r.open))
      .catch((e) => setError(e.message));
  }, [router]);

  const submit = async (e) => {
    e.preventDefault();
    setError("");
    setBusy(true);
    try {
      await api.login(form);
      router.replace("/admin/inquiries");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <>
      <TopBar />
      <main id="main" className={`wrap ${styles.auth}`}>
        <form className={`sec ${styles.form}`} onSubmit={submit}>
          <h1>관리자 로그인</h1>
          {signupOpen && (
            <div className={styles.notice}>
              아직 관리자가 없습니다.{" "}
              <Link href="/admin/signup">
                <b>첫 관리자 만들기 ›</b>
              </Link>
            </div>
          )}
          {error && <div className="error" role="alert">{error}</div>}
          <label className={styles.field}>
            <span>아이디</span>
            <input
              className="input"
              required
              autoComplete="username"
              value={form.loginId}
              onChange={(e) => setForm({ ...form, loginId: e.target.value })}
              autoFocus
            />
          </label>
          <label className={styles.field}>
            <span>비밀번호</span>
            <input
              className="input"
              type="password"
              required
              autoComplete="current-password"
              value={form.password}
              onChange={(e) => setForm({ ...form, password: e.target.value })}
            />
          </label>
          <button className="btn pri" disabled={busy}>
            로그인
          </button>
        </form>
      </main>
    </>
  );
}
