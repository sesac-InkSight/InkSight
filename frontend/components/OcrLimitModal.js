"use client";

import ModalShell from "@/components/ModalShell";
import styles from "./OcrUnavailableModal.module.css";

// 개발·시험 중에는 AI 토큰을 아끼려고 계정당 사진 읽기 횟수를 제한한다. 사진 읽기 화면에 들어올 때 미리 알린다.
export default function OcrLimitModal({ limit, used, onClose }) {
  const title = "개발·시험 중에는 사진 읽기 횟수가 제한됩니다";
  return (
    <ModalShell className={styles.backdrop} role="alertdialog" label={title} onClose={onClose}>
      <div className={styles.modal}>
        <h2>{title}</h2>
        <p>
          AI 사용량(토큰)을 아끼려고 계정당 사진 <b>{limit}장</b>까지만 읽을 수 있습니다. 지금까지 {used}장을 썼고,{" "}
          <b>{Math.max(0, limit - used)}장</b> 남았습니다.
        </p>
        <p>
          사진을 한 장 올릴 때마다 1회로 세며, 올린 사진을 지워도 돌아오지 않습니다. 같은 사진을 다시 읽어도 1회가 더 듭니다.
          서버를 다시 켜면 횟수는 처음으로 돌아갑니다.
        </p>
        <div className={styles.buttons}>
          <button className="btn pri" onClick={onClose} autoFocus>
            확인
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
