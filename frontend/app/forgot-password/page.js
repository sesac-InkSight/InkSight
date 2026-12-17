"use client";

import Link from "next/link";
import { useState } from "react";
import AuthCard, { AuthField, authStyles as s } from "@/components/AuthCard";
import { api } from "@/lib/api";

// 비밀번호 찾기: 가입한 이메일로 비밀번호 재설정 링크를 보낸다.
export default function ForgotPasswordPage() {
  const [email, setEmail] = useState("");
  const [sent, setSent] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  const submit = async (e) => {
    e.preventDefault();
    setError("");
    setBusy(true);
    try {
      const r = await api.resetPassword(email.trim());
      setSent(r.message);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <AuthCard
      title="비밀번호 찾기"
      subtitle="가입한 이메일을 입력하면 비밀번호를 다시 정하는 링크를 보내 드립니다. 링크는 30분 동안 한 번만 쓸 수 있습니다."
      footer={
        <>
          비밀번호가 생각났나요?
          <Link href="/login">로그인</Link>
        </>
      }
    >
      <form className={s.form} onSubmit={submit} noValidate>
        {error && (
          <div className={s.error} role="alert">
            {error}
          </div>
        )}
        {sent && (
          <div className={s.success} role="status">
            {sent}
          </div>
        )}
        <AuthField label="이메일">
          <input
            className={s.input}
            type="email"
            autoComplete="email"
            placeholder="name@hospital.com"
            autoFocus
            value={email}
            onChange={(e) => setEmail(e.target.value)}
          />
        </AuthField>
        <button className={s.submit} disabled={busy || !email.trim()}>
          {busy ? "보내는 중…" : sent ? "다시 보내기" : "재설정 링크 보내기"}
        </button>
        {sent && (
          <Link href="/login" className={s.submit} style={{ display: "grid", placeItems: "center" }}>
            로그인하러 가기
          </Link>
        )}
      </form>
    </AuthCard>
  );
}
