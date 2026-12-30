"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import AdminAccountFields, { accountError } from "@/components/AdminAccountFields";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

// 첫 관리자 만들기. 관리자가 한 명이라도 생기면 이 화면은 닫힌다.
export default function AdminSignupPage() {
  const router = useRouter();
  const [signup, setSignup] = useState(null); // { open, keyRequired }
  const [form, setForm] = useState({ loginId: "", password: "", confirm: "", adminKey: "" });
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .signupOpen()
      .then(setSignup)
      .catch((e) => setError(e.message));
  }, []);

  const submit = async (e) => {
    e.preventDefault();
    const msg = accountError(form);
    if (msg) {
      setError(msg);
      return;
    }
    setBusy(true);
    try {
      await api.signup({ loginId: form.loginId, password: form.password, adminKey: form.adminKey });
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
          <h1>첫 관리자 만들기</h1>
          {signup?.open === false ? (
            <p className="ex">
              이미 관리자가 있습니다. 기존 관리자에게 계정 추가를 요청해 주세요.{" "}
              <Link href="/admin/login">
                <b>로그인 ›</b>
              </Link>
            </p>
          ) : (
            <>
              <p className="ex">처음 만든 계정으로 다른 관리자를 추가할 수 있습니다.</p>
              {error && <div className="error" role="alert">{error}</div>}
              <AdminAccountFields form={form} setForm={setForm} />
              {signup?.keyRequired && (
                <label className={styles.field}>
                  <span>관리자 가입 키 (서버에 설정한 값)</span>
                  <input
                    className="input"
                    type="password"
                    required
                    maxLength={255}
                    autoComplete="off"
                    value={form.adminKey}
                    onChange={(e) => setForm({ ...form, adminKey: e.target.value })}
                  />
                </label>
              )}
              <button className="btn pri" disabled={busy || !signup}>
                관리자 만들기
              </button>
            </>
          )}
        </form>
      </main>
    </>
  );
}
