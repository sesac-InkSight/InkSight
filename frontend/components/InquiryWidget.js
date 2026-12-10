"use client";

import { useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { useToast } from "@/components/Toast";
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
  const [hospitals, setHospitals] = useState([]);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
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

  const showList = open && form.writer.trim() && hospitals.length > 0;

  const pick = (h) => {
    setForm({ ...form, writer: h.name });
    setOpen(false);
  };

  const onKeyDown = (e) => {
    // 한글 조합 중 방향키는 키 이벤트가 두 번 와서 한 칸을 건너뛰므로, 조합 중 이벤트는 무시한다
    if (!showList || e.nativeEvent.isComposing || e.keyCode === 229) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      const d = e.key === "ArrowDown" ? 1 : -1;
      setActive((i) => (i + d + hospitals.length) % hospitals.length);
    } else if (e.key === "Enter" && active >= 0) {
      e.preventDefault(); // 고른 항목이 있을 때만 폼 전송을 막는다
      pick(hospitals[active]);
    } else if (e.key === "Escape") {
      e.stopPropagation(); // 추천만 닫고 문의 창은 그대로 둔다
      setOpen(false);
    }
  };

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
          <div className={styles.modal} role="dialog" aria-label="문의하기">
            <div className={board.head}>
              <h1>문의하기</h1>
              <span className="ex">불편한 점이나 바라는 기능을 알려 주세요.</span>
              <button className="btn sm" style={{ marginLeft: "auto" }} onClick={() => setShow(false)}>
                닫기
              </button>
            </div>
            {error && <div className="error">{error}</div>}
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
              <div className={board.combo}>
                <input
                  className="input"
                  maxLength={45}
                  autoComplete="off"
                  placeholder="병원 이름이나 지역으로 찾기"
                  value={form.writer}
                  onChange={(e) => {
                    set("writer")(e);
                    setOpen(true);
                    setActive(-1);
                  }}
                  onKeyDown={onKeyDown}
                  onBlur={() => setOpen(false)}
                />
                {/* 글자를 친 뒤에만 추천을 보여 준다(클릭만으로는 안 뜸) */}
                {showList && (
                  <ul className={board.suggest}>
                    {hospitals.map((h, i) => (
                      <li
                        key={h.name + h.region}
                        ref={(el) => i === active && el?.scrollIntoView({ block: "nearest" })}
                        className={i === active ? board.sel : ""}
                        onMouseDown={(e) => {
                          e.preventDefault();
                          pick(h);
                        }}
                      >
                        {h.name} <span>{h.region}</span>
                      </li>
                    ))}
                  </ul>
                )}
              </div>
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
