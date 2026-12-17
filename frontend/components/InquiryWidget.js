"use client";

import { useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { useToast } from "@/components/Toast";
import HospitalInput from "@/components/HospitalInput";
import { api } from "@/lib/api";
import styles from "./InquiryWidget.module.css";
import board from "./Board.module.css";

const EMPTY = { category: "기타", targetFunc: "", writer: "", text: "" };

// 모든 화면 우하단의 문의 버튼과 문의 창(로그인 없이). 소속 병원은 직접 쓰거나 추천에서 고르고, 비우면 익명.
export default function InquiryWidget() {
  const pathname = usePathname();
  const [show, setShow] = useState(false);
  const toast = useToast();
  const [options, setOptions] = useState(null);
  const [form, setForm] = useState(EMPTY);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");

  // 문의 종류 목록은 창을 처음 열 때 한 번만 받는다(모든 화면에서 미리 부르지 않는다). 받지 못하면 창을 다시 열 때 또 시도한다
  useEffect(() => {
    if (!show || options) return;
    setError("");
    api.inquiryOptions().then(setOptions).catch((e) => setError(e.message));
  }, [show, options]);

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
      setShow(false);
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  useEffect(() => {
    if (!show) return;
    const onKey = (e) => e.key === "Escape" && setShow(false);
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [show]);

  if (pathname.startsWith("/admin")) return null; // 관리자 화면에는 띄우지 않는다

  return (
    <>
      <button className={`${styles.fab} ${pathname.endsWith("/record") ? styles.raised : ""}`} onClick={() => setShow(true)}>
        문의하기
      </button>
      {show && (
        <div className={styles.backdrop} onMouseDown={(e) => e.target === e.currentTarget && setShow(false)}>
          <div className={styles.modal} role="dialog" aria-modal="true" aria-label="문의하기">
            <div className={board.head}>
              <h1>문의하기</h1>
              <span className="ex">불편한 점이나 바라는 기능을 알려 주세요.</span>
              <button className="btn sm" style={{ marginLeft: "auto" }} onClick={() => setShow(false)}>
                닫기
              </button>
            </div>
            {error && <div className="error" role="alert">{error}</div>}
          <form className={board.form} onSubmit={submit}>
            <div className={board.row}>
              <label className={board.field}>
                <span>문의 종류</span>
                <select className="input" value={form.category} onChange={set("category")}>
                  {options?.categories.map((c) => (
                    <option key={c}>{c}</option>
                  ))}
                </select>
              </label>
              <label className={board.field}>
                <span>관련 기능 (선택)</span>
                <select className="input" value={form.targetFunc} onChange={set("targetFunc")}>
                  <option value="">고르지 않음</option>
                  {options?.targetFuncs.map((c) => (
                    <option key={c}>{c}</option>
                  ))}
                </select>
              </label>
            </div>
            <label className={board.field}>
              <span>소속 병원 (선택, 비워 두면 익명)</span>
              <HospitalInput
                className="input"
                maxLength={100}
                placeholder="병원 이름이나 지역으로 찾기"
                value={form.writer}
                onChange={(v) => setForm({ ...form, writer: v })}
              />
            </label>
            <label className={board.field}>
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
            <div className={board.buttons}>
              <span className="ex" style={{ marginRight: "auto" }}>
                {form.text.length} / 4000
              </span>
              <button className="btn pri" disabled={saving || !form.text.trim()}>
                문의 보내기
              </button>
            </div>
          </form>
          </div>
        </div>
      )}
    </>
  );
}
