"use client";

import { useCallback, useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import AdminAccountFields, { accountError } from "@/components/AdminAccountFields";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const EMPTY = { loginId: "", password: "", confirm: "" };

// 관리자 계정: 목록과 추가. 새 관리자는 로그인한 관리자만 만들 수 있다.
export default function AdminUsersPage() {
  const toast = useToast();
  const [users, setUsers] = useState(null);
  const [clinicians, setClinicians] = useState(null);
  const [sending, setSending] = useState(null); // 메일을 보내는 중인 계정 id
  const [form, setForm] = useState(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    try {
      const [admins, list] = await Promise.all([api.adminUsers(), api.clinicians()]);
      setUsers(admins);
      setClinicians(list);
    } catch (e) {
      setError(e.message);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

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
      setForm(null);
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  const issue = async (c) => {
    if (!window.confirm(`${c.email}로 임시 비밀번호를 보낼까요? 지금 비밀번호는 바로 못 쓰게 되고, 열려 있는 로그인도 모두 끊깁니다.`)) return;
    setSending(c.id);
    try {
      const r = await api.issueTempPassword(c.id);
      toast(`${r.email}로 임시 비밀번호를 보냈습니다.`);
      setClinicians(await api.clinicians());
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSending(null);
    }
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>관리자 계정</h1>
        <span className="sp" />
        <button className="btn pri sm" onClick={() => setForm(EMPTY)}>
          + 관리자 추가
        </button>
      </div>
      {form && (
        <form className={`sec ${styles.form}`} onSubmit={add} style={{ maxWidth: 420 }}>
          <AdminAccountFields form={form} setForm={setForm} />
          <div className={styles.buttons}>
            <button type="button" className="btn" onClick={() => setForm(null)}>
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
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className={styles.head} style={{ marginTop: 28 }}>
        <h1>임상심리사 계정</h1>
        <span className="ex">비밀번호를 잊은 분에게는 임시 비밀번호를 이메일로 보내 주세요.</span>
      </div>
      <div className="sec">
        <table>
          <thead>
            <tr>
              <th style={{ width: 60 }}>번호</th>
              <th>이메일</th>
              <th>소속 병원</th>
              <th style={{ width: 170 }}>가입일</th>
              <th style={{ width: 150 }}></th>
            </tr>
          </thead>
          <tbody>
            {clinicians?.map((c) => (
              <tr key={c.id}>
                <td>{c.id}</td>
                <td>
                  {c.email} {c.tempPassword && <span className="pill p-prog">임시 비밀번호 사용 중</span>}
                </td>
                <td>{c.work || "-"}</td>
                <td className="ex">{c.enrollAt}</td>
                <td>
                  <button className="btn sm" disabled={sending === c.id} onClick={() => issue(c)}>
                    {sending === c.id ? "보내는 중…" : "임시 비밀번호 발급"}
                  </button>
                </td>
              </tr>
            ))}
            {clinicians?.length === 0 && (
              <tr>
                <td colSpan={5} className="ex">가입한 임상심리사가 없습니다.</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
    </AdminFrame>
  );
}
