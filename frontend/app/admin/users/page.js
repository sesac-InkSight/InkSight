"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import AdminFrame from "@/components/AdminFrame";
import AdminAccountFields, { accountError } from "@/components/AdminAccountFields";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const EMPTY = { loginId: "", password: "", confirm: "" };

// 관리자 계정: 목록·추가·삭제. 로그인한 관리자만 할 수 있고 자기 계정은 지울 수 없다.
export default function AdminUsersPage() {
  const toast = useToast();
  const [users, setUsers] = useState(null);
  const [form, setForm] = useState(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const addRef = useRef(null);
  const close = () => {
    flushSync(() => setForm(null));
    addRef.current.focus();
  };
  const [myId, setMyId] = useState(null);

  const load = useCallback(async () => {
    try {
      setUsers(await api.adminUsers());
    } catch (e) {
      setError(e.message);
    }
  }, []);

  useEffect(() => {
    load();
    // 내 계정에는 삭제 버튼을 두지 않는다. 못 알아내면 버튼을 아예 숨긴다
    api
      .me()
      .then((m) => setMyId(m.loginId))
      .catch(() => {});
  }, [load]);

  const remove = async (u) => {
    if (!window.confirm(`관리자 ${u.loginId}을(를) 지울까요? 지운 계정은 되살릴 수 없습니다.`)) return;
    try {
      setUsers(await api.deleteAdmin(u.id));
      toast(`관리자 ${u.loginId}을(를) 지웠습니다.`);
    } catch (err) {
      toast(err.message, "error");
    }
  };

  const add = async (e) => {
    e.preventDefault();
    const msg = accountError(form);
    if (msg) {
      toast(msg, "error");
      return;
    }
    setSaving(true);
    try {
      setUsers(await api.addAdmin({ loginId: form.loginId, password: form.password }));
      toast(`관리자 ${form.loginId}을(를) 추가했습니다.`);
      close();
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>관리자 계정</h1>
        <span className="sp" />
        <button ref={addRef} className="btn pri sm" onClick={() => setForm(EMPTY)}>
          + 관리자 추가
        </button>
      </div>
      {form && (
        <form className={`sec ${styles.form}`} onSubmit={add} style={{ maxWidth: 420 }}>
          <AdminAccountFields form={form} setForm={setForm} />
          <div className={styles.buttons}>
            <button type="button" className="btn" onClick={close}>
              취소
            </button>
            <button className="btn pri" disabled={saving}>
              추가
            </button>
          </div>
        </form>
      )}
      {error && <div className="error" role="alert">{error}</div>}
      <div className="sec">
        <table>
          <thead>
            <tr>
              <th style={{ width: 60 }}>번호</th>
              <th>아이디</th>
              <th style={{ width: 100 }}>권한</th>
              <th style={{ width: 170 }}>만든 날</th>
              <th style={{ width: 80 }}>삭제</th>
            </tr>
          </thead>
          <tbody>
            {users?.map((u) => (
              <tr key={u.id}>
                <td>{u.id}</td>
                <td>{u.loginId}</td>
                <td>
                  <span className="pill p-blue">관리자</span>
                </td>
                <td className="ex">{u.enrollAt}</td>
                <td>
                  {myId && u.loginId !== myId && (
                    <button type="button" className="btn sm" onClick={() => remove(u)}>
                      삭제
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </AdminFrame>
  );
}
