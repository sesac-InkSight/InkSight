"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";
import styles from "@/components/Board.module.css";

// 관리자 비밀번호 변경. 바꾸면 다른 기기의 관리자 로그인은 끊기고 이 기기는 이어진다. 규칙은 백엔드 ChangePasswordRequest와 같다.
export default function AdminPasswordPage() {
  const router = useRouter();
  const toast = useToast();
  const [form, setForm] = useState({ currentPassword: "", newPassword: "", confirm: "" });
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });
  const [loginId, setLoginId] = useState("");

  useEffect(() => {
    // 비밀번호 관리 도구에 알려 줄 아이디. 못 받아도 비밀번호는 바꿀 수 있고, 로그인 확인은 AdminFrame이 한다
    api.me().then((m) => setLoginId(m.loginId || "")).catch(() => {});
  }, []);

  const submit = async (e) => {
    e.preventDefault();
    const problem = !form.currentPassword
      ? "지금 비밀번호를 입력해 주세요."
      : !PASSWORD_RULE.test(form.newPassword)
        ? `새 비밀번호는 ${PASSWORD_HINT}로 입력해 주세요.`
        : form.newPassword !== form.confirm
          ? "새 비밀번호가 서로 다릅니다."
          : "";
    if (problem) {
      setError(problem);
      return;
    }
    setError("");
    setBusy(true);
    try {
      await api.changeAdminPassword({ currentPassword: form.currentPassword, newPassword: form.newPassword });
      toast("비밀번호를 바꿨습니다.");
      router.replace("/admin/inquiries");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <AdminFrame centered>
      <div className={styles.head} style={{ justifyContent: "center" }}>
        <h1>비밀번호 변경</h1>
      </div>
      <form className={`sec ${styles.form}`} onSubmit={submit} style={{ maxWidth: 420, margin: "0 auto" }}>
        {error && (
          <div className="error" role="alert">
            {error}
          </div>
        )}
        {/* 화면에는 안 보인다. 비밀번호 관리 도구가 어느 계정의 비밀번호인지 알게 한다 */}
        <input type="text" name="username" autoComplete="username" value={loginId} readOnly hidden />
        <label className={styles.field}>
          <span>지금 비밀번호</span>
          <input className="input" type="password" autoComplete="current-password" autoFocus value={form.currentPassword} onChange={set("currentPassword")} />
        </label>
        <label className={styles.field}>
          <span>새 비밀번호 ({PASSWORD_HINT})</span>
          <input className="input" type="password" autoComplete="new-password" value={form.newPassword} onChange={set("newPassword")} />
        </label>
        <label className={styles.field}>
          <span>새 비밀번호 확인</span>
          <input className="input" type="password" autoComplete="new-password" value={form.confirm} onChange={set("confirm")} />
        </label>
        <button className="btn pri" disabled={busy}>
          {busy ? "바꾸는 중…" : "비밀번호 바꾸기"}
        </button>
      </form>
    </AdminFrame>
  );
}
