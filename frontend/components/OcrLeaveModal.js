"use client";

import ModalShell from "@/components/ModalShell";
import styles from "./OcrUnavailableModal.module.css";

// 읽은 결과를 기록에 추가하지 않고 기록 화면으로 나가려 할 때 한 번 더 묻는다.
export default function OcrLeaveModal({ onLeave, onCancel }) {
  const title = "읽은 결과가 사라집니다";
  return (
    <ModalShell className={styles.backdrop} role="alertdialog" label={title} onClose={onCancel}>
      <div className={styles.modal}>
        <h2>{title}</h2>
        <p>
          아직 <b>기록에 추가하지 않은</b> 사진 읽기 결과가 있습니다. 지금 기록 화면으로 가면 이 결과(고친 내용 포함)는 사라지고 되돌릴 수 없습니다.
        </p>
        <p>남기려면 취소를 누르고 &quot;기록에 추가&quot;를 먼저 눌러 주세요.</p>
        <div className={styles.buttons} style={{ gap: 8 }}>
          <button className="btn" onClick={onCancel} autoFocus>
            취소
          </button>
          <button className="btn pri" onClick={onLeave}>
            기록 화면으로
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
