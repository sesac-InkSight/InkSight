"use client";

import { useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const EMPTY = { category: "기타", targetFunc: "", writer: "", text: "" };

// 문의하기(로그인 없이). 소속 병원은 직접 쓰거나 추천 목록에서 고르고, 비워 두면 익명으로 보낸다.
export default function NewInquiryPage() {
  const toast = useToast();
  const [options, setOptions] = useState(null);
  const [form, setForm] = useState(EMPTY);
  const [hospitals, setHospitals] = useState([]);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    api.inquiryOptions().then(setOptions).catch((e) => setError(e.message));
  }, []);

  // 병원 이름을 칠 때마다 목록을 다시 찾는다(외부 병원 API로 바꿔도 이 화면은 그대로)
  useEffect(() => {
    const t = setTimeout(() => {
      api
        .searchHospitals(form.writer.trim(), 30)
        .then(setHospitals)
        .catch(() => setHospitals([]));
    }, 200);
    return () => clearTimeout(t);
  }, [form.writer]);

  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });

  const submit = async (e) => {
    e.preventDefault();
    setSaving(true);
    try {
      const r = await api.createInquiry({
        category: form.category,
        targetFunc: form.targetFunc || null,
        writer: form.writer.trim() || null,
        text: form.text,
      });
      toast(`문의를 보냈습니다. 접수 번호 ${r.id}`);
      setForm(EMPTY);
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <TopBar />
      <main className={`wrap ${styles.narrow}`}>
        <div className={styles.head}>
          <h1>문의하기</h1>
          <span className="ex">불편한 점이나 바라는 기능을 알려 주세요. 관리자가 확인한 뒤 처리합니다.</span>
        </div>
        {error && <div className="error">{error}</div>}
        <form className={`sec ${styles.form}`} onSubmit={submit}>
          <div className={styles.row}>
            <label className={styles.field}>
              <span>문의 종류</span>
              <select className="input" value={form.category} onChange={set("category")}>
                {options?.categories.map((c) => (
                  <option key={c}>{c}</option>
                ))}
              </select>
            </label>
            <label className={styles.field}>
              <span>관련 기능 (선택)</span>
              <select className="input" value={form.targetFunc} onChange={set("targetFunc")}>
                <option value="">고르지 않음</option>
                {options?.targetFuncs.map((c) => (
                  <option key={c}>{c}</option>
                ))}
              </select>
            </label>
          </div>
          <label className={styles.field}>
            <span>소속 병원 (선택, 비워 두면 익명)</span>
            <input
              className="input"
              list="hospital-list"
              maxLength={45}
              placeholder="병원 이름이나 지역으로 찾기"
              value={form.writer}
              onChange={set("writer")}
            />
            <datalist id="hospital-list">
              {hospitals.map((h) => (
                <option key={h.name + h.region} value={h.name}>
                  {h.region}
                </option>
              ))}
            </datalist>
          </label>
          <label className={styles.field}>
            <span>내용</span>
            <textarea
              className="input"
              rows={8}
              required
              maxLength={4000}
              placeholder="내담자 이름 등 개인정보는 적지 마세요."
              value={form.text}
              onChange={set("text")}
            />
          </label>
          <div className={styles.buttons}>
            <span className="ex" style={{ marginRight: "auto" }}>
              {form.text.length} / 4000
            </span>
            <button className="btn pri" disabled={saving || !form.text.trim()}>
              문의 보내기
            </button>
          </div>
        </form>
      </main>
    </>
  );
}
