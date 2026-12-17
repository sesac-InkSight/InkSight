"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import AuthCard, { AuthField, authStyles as s } from "@/components/AuthCard";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";

// 비밀번호 변경. 임시 비밀번호로 로그인하면 이 화면으로 온다.
export default function ChangePasswordPage() {
  const router = useRouter();
  const toast = useToast();
  const [me, setMe] = useState(null);
  const [form, setForm] = useState({ currentPassword: "", newPassword: "", confirm: "" });
  const [touched, setTouched] = useState({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .accountMe()
      .then((m) => (m.loggedIn ? setMe(m) : router.replace("/login")))
      .catch((e) => setError(e.message));
  }, [router]);

  const temp = me?.tempPassword;
  const problems = {
    currentPassword: form.currentPassword ? "" : `${temp ? "임시 비밀번호" : "지금 비밀번호"}를 입력해 주세요.`,
    newPassword: PASSWORD_RULE.test(form.newPassword) ? "" : `새 비밀번호는 ${PASSWORD_HINT}로 입력해 주세요.`,
    confirm: form.confirm === form.newPassword ? "" : "새 비밀번호가 서로 다릅니다.",
  };
  const show = (k) => (touched[k] ? problems[k] : "");
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });
  const touch = (k) => () => setTouched((t) => ({ ...t, [k]: true }));

  const submit = async (e) => {
    e.preventDefault();
    setTouched({ currentPassword: true, newPassword: true, confirm: true });
    if (problems.currentPassword || problems.newPassword || problems.confirm) return;
    setError("");
    setBusy(true);
    try {
      await api.changePassword({ currentPassword: form.currentPassword, newPassword: form.newPassword });
      toast("비밀번호를 바꿨습니다.");
      router.replace("/");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <AuthCard
      title="비밀번호 변경"
      subtitle={
        temp
          ? "임시 비밀번호로 로그인했습니다. 계속 쓰려면 새 비밀번호를 정해 주세요."
          : me
            ? `${me.email} 계정의 비밀번호를 바꿉니다.`
            : ""
      }
      footer={!temp && <Link href="/">처음 화면으로</Link>}
    >
      <form className={s.form} onSubmit={submit} noValidate>
        {error && (
          <div className={s.error} role="alert">
            {error}
          </div>
        )}
        <AuthField label={temp ? "임시 비밀번호" : "지금 비밀번호"} error={show("currentPassword")}>
          <input
            className={s.input}
            type="password"
            autoComplete="current-password"
            autoFocus
            aria-invalid={!!show("currentPassword")}
            value={form.currentPassword}
            onChange={set("currentPassword")}
            onBlur={touch("currentPassword")}
          />
        </AuthField>
        <AuthField label="새 비밀번호" error={show("newPassword")} hint={PASSWORD_HINT}>
          <input
            className={s.input}
            type="password"
            autoComplete="new-password"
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
        <button className={s.submit} disabled={busy || !me}>
          {busy ? "바꾸는 중…" : "비밀번호 바꾸기"}
        </button>
      </form>
    </AuthCard>
  );
}
