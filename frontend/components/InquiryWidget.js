"use client";

import { useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { useToast } from "@/components/Toast";
import HospitalInput from "@/components/HospitalInput";
import ModalShell from "@/components/ModalShell";
import { api } from "@/lib/api";
import pick from "@/app/exams/[id]/ocr/ocr.module.css"; // 사진 판독 화면과 같은 모양의 파일 선택 영역
import styles from "./InquiryWidget.module.css";
import board from "./Board.module.css";

const EMPTY = { category: "기타", targetFunc: "", writer: "", text: "" };
// 서버(InquiryService)와 같은 한도
const MAX_IMAGES = 3;
const MAX_IMAGE_BYTES = 10 * 1024 * 1024;
const IMAGE_TYPES = ["image/jpeg", "image/png"];

// 모든 화면 우하단의 문의 버튼과 문의 창(로그인 없이). 소속 병원은 직접 쓰거나 추천에서 고르고, 비우면 익명.
export default function InquiryWidget() {
  const pathname = usePathname();
  const [show, setShow] = useState(false);
  const toast = useToast();
  const [options, setOptions] = useState(null);
  const [form, setForm] = useState(EMPTY);
  const [images, setImages] = useState([]);
  const [imageError, setImageError] = useState("");
  const [isDragging, setIsDragging] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");

  // 문의 종류 목록은 창을 처음 열 때 한 번만 받는다(모든 화면에서 미리 부르지 않는다). 받지 못하면 창을 다시 열 때 또 시도한다
  useEffect(() => {
    if (!show || options) return;
    setError("");
    api.inquiryOptions().then(setOptions).catch((e) => setError(e.message));
  }, [show, options]);

  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });

  const addImages = (files) => {
    const all = Array.from(files);
    const picked = all.filter((f) => IMAGE_TYPES.includes(f.type)); // 끌어다 놓으면 accept가 걸러 주지 않는다
    const next = [...images, ...picked];
    const over =
      next.length > MAX_IMAGES
        ? `이미지는 ${MAX_IMAGES}장까지 첨부할 수 있습니다.`
        : next.reduce((sum, f) => sum + f.size, 0) > MAX_IMAGE_BYTES
          ? "이미지는 합쳐서 10MB까지 첨부할 수 있습니다."
          : "";
    setImageError(over || (picked.length < all.length ? "JPEG 또는 PNG 이미지만 첨부할 수 있습니다." : ""));
    if (!over) setImages(next);
  };

  const handleDrop = (e) => {
    e.preventDefault();
    setIsDragging(false);
    if (images.length < MAX_IMAGES) addImages(e.dataTransfer.files);
  };

  const submit = async (e) => {
    e.preventDefault();
    setSaving(true);
    try {
      const r = await api.createInquiry({
        category: form.category,
        targetFunc: form.targetFunc || null,
        writer: form.writer.trim() || null,
        text: form.text,
      }, images);
      toast(`문의를 보냈습니다. 접수 번호 ${r.id}`);
      setForm(EMPTY);
      setImages([]);
      setImageError("");
      setShow(false);
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  if (pathname.startsWith("/admin")) return null; // 관리자 화면에는 띄우지 않는다

  return (
    <>
      <button className={`${styles.fab} ${pathname.endsWith("/record") ? styles.raised : ""}`} onClick={() => setShow(true)}>
        문의하기
      </button>
      {show && (
        <ModalShell
          label="문의하기"
          onClose={() => setShow(false)}
          onMouseDown={(e) => e.target === e.currentTarget && setShow(false)}
        >
          {/* 선택 영역을 비껴 놓아도 브라우저가 그 파일을 열어 쓰던 글을 잃지 않게 막는다 */}
          <div className={styles.modal} onDragOver={(e) => e.preventDefault()} onDrop={(e) => e.preventDefault()}>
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
            <div className={board.field}>
              <label htmlFor="inquiry-hospital">
                <span>소속 병원 (선택, 비워 두면 익명)</span>
              </label>
              <HospitalInput
                id="inquiry-hospital"
                className="input"
                maxLength={100}
                placeholder="병원 이름이나 지역으로 찾기"
                value={form.writer}
                onChange={(v) => setForm({ ...form, writer: v })}
              />
            </div>
            <div>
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
              <div className="ex" style={{ textAlign: "right" }}>
                {form.text.length} / 4000
              </div>
            </div>
            {/* board.field는 안의 span을 모두 작은 제목 글씨로 바꿔서 쓰지 않는다 */}
            <div style={{ display: "grid", gap: 10 }}>
              <div className="ex">이미지 첨부 (선택)</div>
              <label
                className={`${pick.pick} ${isDragging ? pick.dragging : ""} ${images.length >= MAX_IMAGES ? pick.pickOff : ""}`}
                onDragOver={(e) => {
                  e.preventDefault();
                  setIsDragging(true);
                }}
                onDragLeave={() => setIsDragging(false)}
                onDrop={handleDrop}
              >
                <span className={pick.pickIcon} aria-hidden="true">
                  ＋
                </span>
                <b>{isDragging ? "여기에 놓으세요" : "이미지 선택"}</b>
                <span className={pick.pickSub}>
                  클릭하거나 이미지를 여기로 끌어다 놓으세요 (JPEG·PNG {MAX_IMAGES}장까지, 합쳐서 10MB)
                </span>
                <input
                  type="file"
                  multiple
                  accept={IMAGE_TYPES.join(",")}
                  disabled={images.length >= MAX_IMAGES}
                  className={pick.fileInput}
                  onChange={(e) => {
                    addImages(e.target.files);
                    e.target.value = ""; // 뺀 파일을 다시 고를 수 있게 비운다
                  }}
                />
              </label>
              <span className="ex">내담자 정보가 보이는 화면은 가리고 올려 주세요.</span>
              {imageError && <div className="error" role="alert">{imageError}</div>}
              {images.map((f, i) => (
                <div key={i}>
                  {f.name}{" "}
                  <button type="button" className="btn sm" aria-label={`${f.name} 빼기`} onClick={() => setImages(images.filter((x) => x !== f))}>
                    빼기
                  </button>
                </div>
              ))}
            </div>
            <div className={board.buttons}>
              <button className="btn pri" disabled={saving || !form.text.trim()}>
                문의 보내기
              </button>
            </div>
          </form>
          </div>
        </ModalShell>
      )}
    </>
  );
}
