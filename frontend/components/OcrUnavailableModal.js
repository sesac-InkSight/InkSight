"use client";

import { useEffect } from "react";
import styles from "./OcrUnavailableModal.module.css";

const TEXT = {
  PROVIDER_OFF: {
    title: "사진 읽기 AI가 꺼져 있어 분석할 수 없습니다",
    body: "서버에서 사진 읽기 AI 연결이 꺼져 있습니다(시험용 더미 모드). AI 서버(ai-server)를 켜고, 백엔드를 환경 변수 INKSIGHT_AI_OCR_PROVIDER=server로 다시 시작해 주세요. API 키는 AI 서버에만 둡니다.",
  },
  UNKNOWN: {
    title: "사진 읽기를 사용할 수 없습니다",
    body: "서버 상태를 확인하지 못했습니다. 백엔드가 실행 중인지 확인한 뒤 다시 시도해 주세요.",
  },
};

// 사진 읽기를 쓸 수 없는 환경일 때 뜨는 창. 닫으면 지금 화면에 머문다(다음 화면으로 넘어가지 않는다).
export default function OcrUnavailableModal({ reason, onClose, closeLabel = "확인" }) {
  const t = TEXT[reason] || TEXT.UNKNOWN;

  useEffect(() => {
    const onKey = (e) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div className={styles.backdrop} role="alertdialog" aria-modal="true" aria-label={t.title}>
      <div className={styles.modal}>
        <h2>{t.title}</h2>
        <p>{t.body}</p>
        <div className={styles.buttons}>
          <button className="btn pri" onClick={onClose} autoFocus>
            {closeLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
