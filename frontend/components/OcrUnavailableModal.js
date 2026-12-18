"use client";

import ModalShell from "@/components/ModalShell";
import styles from "./OcrUnavailableModal.module.css";

const TEXT = {
  PROVIDER_OFF: {
    title: "사진 읽기 AI가 꺼져 있어 분석할 수 없습니다",
    body: "서버에서 사진 읽기 AI 연결이 꺼져 있습니다(시험용 더미 모드). AI 서버(ai-server)를 켜고, 백엔드를 환경 변수 INKSIGHT_AI_OCR_PROVIDER=server로 다시 시작해 주세요. API 키는 AI 서버에만 둡니다.",
  },
  LOGIN_REQUIRED: {
    title: "로그인한 뒤에 사진 읽기를 쓸 수 있습니다",
    body: "사진 읽기는 AI 사용량이 들어서 로그인한 계정만 쓸 수 있습니다. 위쪽의 [로그인]으로 들어온 뒤 다시 시도해 주세요. 검사 기록은 직접 입력할 수도 있습니다.",
  },
  OCR_LIMIT_REACHED: {
    title: "사진 읽기 횟수를 모두 썼습니다",
    body: "개발·시험 중에는 AI 사용량을 아끼려고 계정당 사진 읽기 횟수를 제한합니다. 이 계정은 한도를 모두 썼습니다. 검사 기록은 직접 입력해 주세요. 한도는 관리자가 서버 설정으로 바꿀 수 있습니다.",
  },
  AI_QUOTA_EXHAUSTED: {
    title: "AI 사용량을 모두 써서 사진을 읽을 수 없습니다",
    body: "AI 사용 한도(토큰)가 바닥나 지금은 사진 읽기를 쓸 수 없습니다. 검사 기록은 직접 입력해 주세요. 관리자가 AI 사용 한도를 늘리면 다시 쓸 수 있습니다.",
  },
  UNKNOWN: {
    title: "사진 읽기를 사용할 수 없습니다",
    body: "서버 상태를 확인하지 못했습니다. 백엔드가 실행 중인지 확인한 뒤 다시 시도해 주세요.",
  },
};

// 사진 읽기를 쓸 수 없는 환경일 때 뜨는 창. 닫으면 지금 화면에 머문다(다음 화면으로 넘어가지 않는다).
export default function OcrUnavailableModal({ reason, onClose, closeLabel = "확인" }) {
  const t = TEXT[reason] || TEXT.UNKNOWN;

  return (
    <ModalShell className={styles.backdrop} role="alertdialog" label={t.title} onClose={onClose}>
      <div className={styles.modal}>
        <h2>{t.title}</h2>
        <p>{t.body}</p>
        <div className={styles.buttons}>
          <button className="btn pri" onClick={onClose} autoFocus>
            {closeLabel}
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
