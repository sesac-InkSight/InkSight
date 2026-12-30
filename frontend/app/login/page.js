"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import AuthCard, { AuthField, authStyles as s } from "@/components/AuthCard";
import { api } from "@/lib/api";

// 임상심리사 로그인. 이메일이 곧 아이디. 가입 인증 메일의 링크(?verify=...)로 들어오면 로그인하면서 인증을 끝낸다.
export default function LoginPage() {
  const router = useRouter();
  const [form, setForm] = useState({ email: "", password: "", rememberMe: false });
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [verifyToken, setVerifyToken] = useState(null);

  useEffect(() => {
    const token = new URLSearchParams(window.location.search).get("verify");
    if (!token) return;
    setVerifyToken(token);
    // 토큰이 주소창과 방문 기록에 남지 않게 지운다
    window.history.replaceState(null, "", window.location.pathname);
  }, []);

  useEffect(() => {
    api
      .accountMe()
      .then((m) => m.loggedIn && router.replace("/"))
      .catch(() => {});
  }, [router]);

  const submit = async (e) => {
    e.preventDefault();
    setError("");
    setBusy(true);
    try {
      await api.accountLogin({ email: form.email.trim(), password: form.password, rememberMe: form.rememberMe, verifyToken });
      router.replace("/");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <AuthCard
      title="로그인"
      subtitle="가입한 이메일과 비밀번호로 로그인해 주세요."
      footer={
        <>
          아직 계정이 없나요?
          <Link href="/signup">회원가입</Link>
        </>
      }
    >
      <form className={s.form} onSubmit={submit} noValidate>
        {error && (
          <div className={s.error} role="alert">
            {error}
          </div>
        )}
        {verifyToken && !error && (
          <div className={s.success} role="status">
            가입한 이메일과 비밀번호로 로그인하면 이메일 인증이 끝납니다.
          </div>
        )}
        <AuthField label="이메일">
          <input
            className={s.input}
            type="email"
            autoComplete="username"
            placeholder="name@hospital.com"
            required
            autoFocus
            value={form.email}
            onChange={(e) => setForm({ ...form, email: e.target.value })}
          />
        </AuthField>
        <AuthField label="비밀번호">
          <input
            className={s.input}
            type="password"
            autoComplete="current-password"
            required
            value={form.password}
            onChange={(e) => setForm({ ...form, password: e.target.value })}
          />
        </AuthField>
        <label className={s.remember}>
          <input
            type="checkbox"
            checked={form.rememberMe}
            onChange={(e) => setForm({ ...form, rememberMe: e.target.checked })}
          />
          자동 로그인
        </label>
        <button className={s.submit} disabled={busy || !form.email || !form.password}>
          {busy ? "로그인 중…" : "로그인"}
        </button>
        <div className={s.links}>
          <Link href="/">처음 화면으로</Link>
          <Link href="/forgot-password">비밀번호가 기억나지 않으세요?</Link>
        </div>
      </form>
    </AuthCard>
  );
}
