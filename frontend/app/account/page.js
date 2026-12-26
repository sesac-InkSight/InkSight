"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState, useRef } from "react";
import { flushSync } from "react-dom";
import { AuthField, authStyles as s, focusInvalid } from "@/components/AuthCard";
import HospitalInput from "@/components/HospitalInput";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";

// 마이페이지: 소속 병원 변경과 비밀번호 변경.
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
  const withdrawDialog = useRef(null);
  const [withdrawPassword, setWithdrawPassword] = useState("");
  const [withdrawError, setWithdrawError] = useState("");
  const [withdrawBusy, setWithdrawBusy] = useState(false);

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

  const problems = {
    currentPassword: form.currentPassword ? "" : "지금 비밀번호를 입력해 주세요.",
    newPassword: PASSWORD_RULE.test(form.newPassword) ? "" : `새 비밀번호는 ${PASSWORD_HINT}으로 입력해 주세요.`,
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
    // 오류 표시가 화면에 그려진 뒤에 초점을 옮긴다
    flushSync(() => setTouched({ currentPassword: true, newPassword: true, confirm: true }));
    if (problems.currentPassword || problems.newPassword || problems.confirm) return focusInvalid(e.target);
    setError("");
    setBusy(true);
    try {
      await api.changePassword({ currentPassword: form.currentPassword, newPassword: form.newPassword });
      toast("비밀번호를 바꿨습니다.");
      setForm({ currentPassword: "", newPassword: "", confirm: "" });
      setTouched({});
      setBusy(false);
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

    // 취소 버튼이나 ESC로 닫히면 입력하던 내용을 지운다
  const resetWithdraw = () => {
    setWithdrawPassword("");
    setWithdrawError("");
  };

  const withdraw = async (e) => {
    e.preventDefault();
    if (withdrawBusy) return;
    if (!withdrawPassword) {
      setWithdrawError("비밀번호를 입력해 주세요.");
      return;
    }
    setWithdrawError("");
    setWithdrawBusy(true);
    try {
      await api.accountWithdraw({ password: withdrawPassword });
      toast("회원탈퇴가 완료되었습니다.");
      router.replace("/notices");
    } catch (err) {
      setWithdrawError(err.message);
      setWithdrawBusy(false);
    }
  };

  return (
    <>
      <TopBar />
      <main id="main" className="wrap" style={{ maxWidth: 520 }}>
        <h1 style={{ fontSize: 20, margin: "4px 0 4px" }}>마이페이지</h1>
        <p className="ex" style={{ margin: "0 0 16px" }}>{me ? me.email : ""}</p>
        {/* .sec은 넘치는 것을 숨기므로, 병원 추천 목록이 카드 밖으로 나올 수 있게 푼다 */}
        <section className="sec" style={{ padding: 20, marginBottom: 16, overflow: "visible" }}>
          <h2 style={{ fontSize: 16, margin: "0 0 4px" }}>소속 병원</h2>
          <form className={s.form} style={{ marginTop: 12 }} onSubmit={saveWork} noValidate>
            {workError && (
              <div className={s.error} role="alert">
                {workError}
              </div>
            )}
            <AuthField htmlFor="work" label={<>소속 병원<small>(비우면 소속 없음)</small></>}>
              <HospitalInput
                id="work"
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
            <AuthField label="지금 비밀번호" error={show("currentPassword")}>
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
        <section className="sec" style={{ padding: 20, marginTop: 16, display: "grid" }}>
          <h2 style={{ fontSize: 16, margin: "0 0 4px" }}>회원탈퇴</h2>
          <p className="ex" style={{ margin: "0 0 12px" }}>탈퇴하면 계정을 되돌릴 수 없습니다.</p>
          <button
            className={s.submit}
            style={{ background: "#d92d20", borderColor: "#d92d20", color: "#fff" }}
            disabled={!me}
            onClick={() => withdrawDialog.current?.showModal()}
          >
            회원탈퇴
          </button>
        </section>

        <dialog
          ref={withdrawDialog}
          aria-labelledby="withdraw-title"
          onClose={resetWithdraw}
          onCancel={(e) => withdrawBusy && e.preventDefault()}
          style={{
            width: "calc(100% - 32px)",
            maxWidth: 400,
            margin: "auto",
            padding: 20,
            border: "none",
            borderRadius: 12,
            boxShadow: "0 0 0 100vmax rgba(0, 0, 0, 0.45)",
          }}
        >
          <h2 id="withdraw-title" style={{ fontSize: 16, margin: "0 0 4px" }}>정말 탈퇴하시겠어요?</h2>
          <p className="ex" style={{ margin: 0 }}>
            탈퇴하면 계정을 되돌릴 수 없습니다. 계속하려면 비밀번호를 입력해 주세요.
          </p>
          <form className={s.form} style={{ marginTop: 12 }} onSubmit={withdraw} noValidate>
            {withdrawError && (
              <div className={s.error} role="alert">
                {withdrawError}
              </div>
            )}
            <AuthField label="비밀번호">
              <input
                className={s.input}
                type="password"
                autoComplete="current-password"
                aria-invalid={!!withdrawError}
                value={withdrawPassword}
                onChange={(e) => setWithdrawPassword(e.target.value)}
              />
            </AuthField>
            <div style={{ display: "flex", gap: 8 }}>
              <button
                type="button"
                className={s.submit}
                style={{ flex: 1, background: "#e5e7eb", borderColor: "#e5e7eb", color: "#374151" }}
                disabled={withdrawBusy}
                onClick={() => withdrawDialog.current?.close()}
              >
                취소
              </button>
              <button
                className={s.submit}
                style={{ flex: 1, background: "#d92d20", borderColor: "#d92d20", color: "#fff" }}
                disabled={withdrawBusy}
              >
                {withdrawBusy ? "탈퇴하는 중…" : "탈퇴하기"}
              </button>
            </div>
          </form>
        </dialog>
      </main>
    </>
  );
}
