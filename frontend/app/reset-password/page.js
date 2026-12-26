"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { flushSync } from "react-dom";
import AuthCard, { AuthField, authStyles as s, focusInvalid } from "@/components/AuthCard";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";

// 비밀번호 재설정: 메일의 링크(?token=...)로 들어와 새 비밀번호를 정한다.
export default function ResetPasswordPage() {
  const router = useRouter();
  const toast = useToast();
  const [token, setToken] = useState(null); // null: 아직 읽는 중, "": 링크에 토큰이 없다
  const [form, setForm] = useState({ newPassword: "", confirm: "" });
  const [touched, setTouched] = useState({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setToken(new URLSearchParams(window.location.search).get("token") || "");
    // 토큰이 주소창과 방문 기록에 남지 않게 지운다
    window.history.replaceState(null, "", window.location.pathname);
  }, []);

  const problems = {
    newPassword: PASSWORD_RULE.test(form.newPassword) ? "" : `새 비밀번호는 ${PASSWORD_HINT}으로 입력해 주세요.`,
    confirm: form.confirm === form.newPassword ? "" : "새 비밀번호가 서로 다릅니다.",
  };
  const show = (k) => (touched[k] ? problems[k] : "");
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });
  const touch = (k) => () => setTouched((t) => ({ ...t, [k]: true }));

  const submit = async (e) => {
    e.preventDefault();
    // 오류 표시가 화면에 그려진 뒤에 초점을 옮긴다
    flushSync(() => setTouched({ newPassword: true, confirm: true }));
    if (problems.newPassword || problems.confirm) return focusInvalid(e.target);
    setError("");
    setBusy(true);
    try {
      const r = await api.confirmReset(token, form.newPassword);
      toast(r.message);
      router.replace("/login");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  if (token === null) return null;
  if (!token) {
    return (
      <AuthCard
        title="재설정 링크가 올바르지 않습니다"
        subtitle="메일에 있는 링크를 그대로 열어 주세요. 링크가 끊겼다면 비밀번호 찾기를 다시 해 주세요."
        footer={<Link href="/login">로그인</Link>}
      >
        <Link href="/forgot-password" className={s.submit} style={{ display: "grid", placeItems: "center" }}>
          비밀번호 찾기
        </Link>
      </AuthCard>
    );
  }

  return (
    <AuthCard title="새 비밀번호 정하기" subtitle="새로 쓸 비밀번호를 입력해 주세요." footer={<Link href="/login">로그인</Link>}>
      <form className={s.form} onSubmit={submit} noValidate>
        {error && (
          <div className={s.error} role="alert">
            {error} <Link href="/forgot-password">비밀번호 찾기 다시 하기</Link>
          </div>
        )}
        <AuthField label="새 비밀번호" hint={PASSWORD_HINT} error={show("newPassword")}>
          <input
            className={s.input}
            type="password"
            autoComplete="new-password"
            autoFocus
            aria-invalid={!!show("newPassword")}
            value={form.newPassword}
            onChange={set("newPassword")}
            onBlur={touch("newPassword")}
          />
        </AuthField>
        <AuthField label="새 비밀번호 확인" error={show("confirm")}>
          <input
            className={s.input}
            type="password"
            autoComplete="new-password"
            aria-invalid={!!show("confirm")}
            value={form.confirm}
            onChange={set("confirm")}
            onBlur={touch("confirm")}
          />
        </AuthField>
        <button className={s.submit} disabled={busy}>
          {busy ? "바꾸는 중…" : "비밀번호 바꾸기"}
        </button>
      </form>
    </AuthCard>
  );
}
