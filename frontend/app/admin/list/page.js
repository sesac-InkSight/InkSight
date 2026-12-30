"use client";

import { useCallback, useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const ALL = "all";

// 강제 로그아웃: 전체 또는 사용자별로 열려 있는 세션을 끊는다. 끊긴 사용자는 다음 요청부터 로그인이 필요하다.
export default function AdminForceLogoutPage() {
  const toast = useToast();
  const [users, setUsers] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(null); // 처리 중인 대상: ALL 또는 사용자 id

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

  const run = async (target, question, action, done) => {
    if (!window.confirm(question)) return;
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

  const logoutAll = () =>
    run(
      ALL,
      "모든 사용자를 강제 로그아웃할까요?\n저장하지 않은 작업은 사라질 수 있습니다.",
      () => api.forceLogoutAll(),
      "모든 사용자를 강제 로그아웃했습니다."
    );

  const logoutOne = (u) =>
    run(
      u.id,
      `${u.loginId} 사용자를 강제 로그아웃할까요?\n저장하지 않은 작업은 사라질 수 있습니다.`,
      () => api.forceLogout(u.loginId),
      `${u.loginId} 사용자를 강제 로그아웃했습니다.`
    );

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>사용자 리스트</h1>
        <span className="sp" />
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
                    onClick={() => logoutOne(u)}
                    aria-label={`${u.loginId} 강제 로그아웃`}
                  >
                    {busy === u.id ? "처리 중…" : "로그아웃"}
                  </button>
                </td>
              </tr>
            ))}
            {users?.length === 0 && (
              <tr>
                <td colSpan={5}>사용자가 없습니다.</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
    </AdminFrame>
  );
}