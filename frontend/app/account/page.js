"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { AuthField, authStyles as s } from "@/components/AuthCard";
import HospitalInput from "@/components/HospitalInput";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";

// 마이페이지: 소속 병원 변경과 비밀번호 변경. 임시 비밀번호로 로그인하면 이 화면으로 온다.
export default function MyPage() {
  const router = useRouter();
  const toast = useToast();
  const [me, setMe] = useState(null);
  const [work, setWork] = useState("");
  const [workError, setWorkError] = useState("");
  const [workBusy, setWorkBusy] = useState(false);
  const [form, setForm] = useState({ currentPassword: "", newPassword: "", confirm: "" });
  const [touched, setTouched] = useState({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .accountMe()
      .then((m) => {
        if (!m.loggedIn) return router.replace("/login");
        setMe(m);
        setWork(m.work || "");
      })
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

  const saveWork = async (e) => {
    e.preventDefault();
    setWorkError("");
    setWorkBusy(true);
    try {
      const m = await api.updateWork(work.trim());
      setMe(m);
      setWork(m.work || "");
      toast("소속 병원을 바꿨습니다.");
    } catch (err) {
      setWorkError(err.message);
    } finally {
      setWorkBusy(false);
    }
  };

  const savePassword = async (e) => {
    e.preventDefault();
    setTouched({ currentPassword: true, newPassword: true, confirm: true });
    if (problems.currentPassword || problems.newPassword || problems.confirm) return;
    setError("");
    setBusy(true);
    try {
      await api.changePassword({ currentPassword: form.currentPassword, newPassword: form.newPassword });
      toast("비밀번호를 바꿨습니다.");
      if (temp) return router.replace("/"); // 임시 비밀번호를 바꿨으니 이제 쓰던 화면으로 간다
      setForm({ currentPassword: "", newPassword: "", confirm: "" });
      setTouched({});
      setBusy(false);
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <>
      <TopBar />
      <main className="wrap" style={{ maxWidth: 520 }}>
        <h1 style={{ fontSize: 20, margin: "4px 0 4px" }}>마이페이지</h1>
        <p className="ex" style={{ margin: "0 0 16px" }}>{me ? me.email : ""}</p>
        {temp && (
          <div className="error" role="alert" style={{ marginBottom: 12 }}>
            임시 비밀번호로 로그인했습니다. 계속 쓰려면 아래에서 새 비밀번호를 정해 주세요.
          </div>
        )}

        {/* .sec은 넘치는 것을 숨기므로, 병원 추천 목록이 카드 밖으로 나올 수 있게 푼다 */}
        <section className="sec" style={{ padding: 20, marginBottom: 16, overflow: "visible" }}>
          <h2 style={{ fontSize: 16, margin: "0 0 4px" }}>소속 병원</h2>
          <form className={s.form} style={{ marginTop: 12 }} onSubmit={saveWork} noValidate>
            {workError && (
              <div className={s.error} role="alert">
                {workError}
              </div>
            )}
            <AuthField label={<>소속 병원<small>(비우면 소속 없음)</small></>}>
              <HospitalInput
                className={s.input}
                placeholder="예: OO대학교병원 정신건강의학과"
                maxLength={100}
                value={work}
                onChange={setWork}
              />
            </AuthField>
            <button className={s.submit} disabled={workBusy || !me || work.trim() === (me.work || "")}>
              {workBusy ? "저장하는 중…" : "소속 병원 저장"}
            </button>
          </form>
        </section>

        <section className="sec" style={{ padding: 20 }}>
          <h2 style={{ fontSize: 16, margin: "0 0 4px" }}>비밀번호 변경</h2>
          <form className={s.form} style={{ marginTop: 12 }} onSubmit={savePassword} noValidate>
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
        </section>
      </main>
    </>
  );
}
