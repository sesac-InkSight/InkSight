"use client";

import { useState } from "react";
import ModalShell from "@/components/ModalShell";
import { api } from "@/lib/api";
import styles from "./ExamEditModal.module.css";

// 내담자 리스트에서 코드·이름·검사일을 한 번에 고치는 창
export default function ExamEditModal({ item, onClose, onSaved }) {
  const [form, setForm] = useState({ clientCode: item.clientCode, clientName: item.clientName || "", examDate: item.examDate });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const set = (key) => (e) => {
    setError("");
    setForm({ ...form, [key]: e.target.value });
  };

  const save = async (e) => {
    e.preventDefault();
    setSaving(true);
    try {
      await api.updateExam(item.id, form);
      onSaved();
    } catch (err) {
      setError(err.message);
      setSaving(false);
    }
  };

  return (
    <ModalShell label="검사 정보 수정" onClose={onClose}>
      <form className={styles.modal} onSubmit={save}>
        <h2>검사 정보 수정</h2>
        <label>
          <span>내담자 코드</span>
          <input className="input" required maxLength={45} value={form.clientCode} onChange={set("clientCode")} autoFocus />
        </label>
        <label>
          <span>내담자 이름 (선택)</span>
          <input className="input" maxLength={45} value={form.clientName} onChange={set("clientName")} />
        </label>
        <label>
          <span>검사일</span>
          <input className="input" type="date" required value={form.examDate} onChange={set("examDate")} />
        </label>
        {error && (
          <p className={styles.error} role="alert">
            {error}
          </p>
        )}
        <div className={styles.buttons}>
          <button type="button" className="btn" onClick={onClose}>
            취소
          </button>
          <button type="submit" className="btn pri" disabled={saving}>
            저장
          </button>
        </div>
      </form>
    </ModalShell>
  );
}
