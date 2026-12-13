"use client";

import { useEffect } from "react";
import styles from "./OcrUnavailableModal.module.css";

const TEXT = {
  NO_API_KEY: {
    title: "AI API Key가 없어 분석할 수 없습니다",
    body: "검사지 사진을 읽으려면 서버에 AI API Key가 필요합니다. 서버를 실행하는 환경에 환경 변수 AI_API_KEY를 넣고 다시 시작해 주세요. 키는 파일에 적지 말고 환경 변수로만 넣어야 합니다.",
  },
  PROVIDER_OFF: {
    title: "사진 읽기 AI가 꺼져 있어 분석할 수 없습니다",
    body: "서버에서 사진 읽기 AI 연결이 꺼져 있습니다(시험용 더미 모드). 환경 변수 INKSIGHT_AI_OCR_PROVIDER=claude를 넣고 서버를 다시 시작해 주세요.",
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
