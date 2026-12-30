"use client";

import { useCallback, useEffect, useState, useRef } from "react";
import AdminFrame from "@/components/AdminFrame";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const ALL = "all";
const DEFAULT_GUARD_MINUTES = 1440; // 하루
const MAX_GUARD_MINUTES = 2880; // 이틀. 서버의 상한과 같다

// 차단 시간을 분으로 입력받는 모달
function GuardDialog({ user, onClose, onSubmit }) {
  const ref = useRef(null);
  const [minutes, setMinutes] = useState(String(DEFAULT_GUARD_MINUTES));

  useEffect(() => {
    if (!ref.current.open) ref.current.showModal();
  }, []);

  const submit = (e) => {
    e.preventDefault();
    ref.current.close(); // 모달이 열려 있으면 토스트가 가려지므로 먼저 닫는다
    onSubmit(user, Number(minutes));
  };

  return (
    <dialog ref={ref} className={styles.guardDialog} onClose={onClose} aria-labelledby="guard-title">
      <form onSubmit={submit}>
        <h2 id="guard-title">로그인 차단</h2>
        <p>{user === ALL ? "모든 사용자" : user.loginId}</p>
        <label className={styles.guardInput}>
          <input
            type="number"
            min={1}
            max={MAX_GUARD_MINUTES}
            step={1}
            required
            value={minutes}
            onChange={(e) => setMinutes(e.target.value)}
          />
          <span>분 차단합니다.</span>
        </label>
        <p className={styles.guardHint}>새 로그인만 막습니다. 이미 로그인한 상태는 유지됩니다.</p>
        <div className={styles.buttons}>
          <button type="button" className="btn" onClick={() => ref.current.close()}>
            취소
          </button>
          <button className="btn pri">차단</button>
        </div>
      </form>
    </dialog>
  );
}

// 사용자 리스트: 로그인 상태를 보고, 새 로그인을 일정 시간 막거나 열려 있는 세션을 끊는다. 차단과 강제 로그아웃은 별개다.
export default function AdminForceLogoutPage() {
  const toast = useToast();
  const [users, setUsers] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(null); // 처리 중인 대상: ALL, "logout-번호", "guard-번호"
  const [guardTarget, setGuardTarget] = useState(null); // 차단 모달을 띄운 사용자

  const load = useCallback(async () => {
    try {
      setUsers(await api.adminUsers("USER"));
      setError("");
    } catch (e) {
      setError(e.message);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const execute = async (target, action, done) => {
    setBusy(target);
    try {
      await action();
      await load();
      toast(done);
    } catch (e) {
      toast(e.message, "error");
    } finally {
      setBusy(null);
    }
  };

  const run = async (target, question, action, done) => {
    if (!window.confirm(question)) return;
    await execute(target, action, done);
  };

  const logoutAll = () =>
    run(
      ALL,
      "본인을 제외한 모든 사용자와 관리자를 강제 로그아웃할까요?\n저장하지 않은 작업은 사라질 수 있습니다.",
      () => api.forceLogoutAll(),
      "모든 사용자를 강제 로그아웃했습니다."
    );

  const logoutOne = (u) =>
    run(
      `logout-${u.id}`,
      `${u.loginId} 사용자를 강제 로그아웃할까요?\n저장하지 않은 작업은 사라질 수 있습니다.`,
      () => api.forceLogout(u.loginId),
      `${u.loginId} 사용자를 강제 로그아웃했습니다.`
    );
  
// 확인은 모달에서 이미 받았으므로 바로 실행한다
const guard = (u, minutes) =>
  u === ALL
    ? execute(
        "guard-all",
        () => api.guardAllUsers(minutes),
        `모든 사용자의 로그인을 ${minutes}분 동안 차단했습니다.`
      )
    : execute(
        `guard-${u.id}`,
        () => api.guardUser(u.loginId, minutes),
        `${u.loginId} 사용자의 로그인을 ${minutes}분 동안 차단했습니다.`
      );

const releaseAll = () =>
  run(
    "guard-all",
    "전체 로그인 차단을 해제할까요?\n개별로 차단한 사용자는 계속 차단됩니다.",
    () => api.releaseAllUsers(),
    "전체 로그인 차단을 해제했습니다."
  );

  const release = (u) =>
    run(
      `guard-${u.id}`,
      `${u.loginId} 사용자의 로그인 차단을 해제할까요?`,
      () => api.releaseUser(u.loginId),
      `${u.loginId} 사용자의 로그인 차단을 해제했습니다.`
    );

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>사용자 리스트</h1>
        <span className="sp" />
        <button type="button" className="btn sm" disabled={busy !== null} onClick={() => setGuardTarget(ALL)}>
          {busy === "guard-all" ? "처리 중…" : "전체 로그인 차단"}
        </button>
        <button type="button" className="btn sm" disabled={busy !== null} onClick={releaseAll}>
          전체 차단 해제
        </button>
        <button type="button" className="btn pri sm" disabled={busy !== null} onClick={logoutAll}>
          {busy === ALL ? "처리 중…" : "전체 강제 로그아웃"}
        </button>
      </div>
      {error && <div className="error" role="alert">{error}</div>}
      <div className="sec">
        <table>
          <thead>
            <tr>
              <th style={{ width: 60 }}>번호</th>
              <th>아이디</th>
              <th style={{ width: 170 }}>만든 날</th>
              <th style={{ width: 100 }}>로그인 상태</th>
              <th style={{ width: 120 }}>로그인 차단</th>
              <th style={{ width: 140 }}>강제 로그아웃</th>
            </tr>
          </thead>
          <tbody>
            {users?.map((u) => (
              <tr key={u.id}>
                <td>{u.id}</td>
                <td>{u.loginId}</td>
                <td className="ex">{u.enrollAt}</td>
                <td>
                  <span className={`${styles.loginBadge} ${u.loggedIn ? styles.loggedIn : styles.loggedOut}`}>
                    {u.loggedIn ? "로그인" : "로그아웃"}
                  </span>
                </td>
                <td>
                  <button
                    type="button"
                    className="btn sm"
                    disabled={busy !== null}
                    onClick={() => (u.guarded ? release(u) : setGuardTarget(u))}
                    aria-label={`${u.loginId} ${u.guarded ? "차단 해제" : "로그인 차단"}`}
                  >
                    {busy === `guard-${u.id}` ? "처리 중…" : u.guarded ? "차단 해제" : "로그인 차단"}
                  </button>
                </td>
                <td>
                  <button
                    type="button"
                    className="btn sm"
                    disabled={busy !== null}
                    onClick={() => logoutOne(u)}
                    aria-label={`${u.loginId} 강제 로그아웃`}
                  >
                    {busy === `logout-${u.id}` ? "처리 중…" : "로그아웃"}
                  </button>
                </td>
              </tr>
            ))}
            {users?.length === 0 && (
              <tr>
                <td colSpan={6}>사용자가 없습니다.</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
      {guardTarget && (
        <GuardDialog user={guardTarget} onClose={() => setGuardTarget(null)} onSubmit={guard} />
      )}
    </AdminFrame>
  );
}