"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import ModalShell from "@/components/ModalShell";
import styles from "./OcrUnavailableModal.module.css";

// 기록 화면에서 방금 동의했으면 사진 읽기 화면에서 다시 묻지 않는다.
// 메모리에만 두므로 새로고침하거나 주소를 직접 치고 들어오면 다시 묻는다.
let allowed = false;
export const allowOcrOnce = () => {
  allowed = true;
};

export default function OcrConsentModal({ importMode = false, onAgree, onRefuse }) {
  const [checked, setChecked] = useState(false);
  const title = "개인정보 수집 동의";
  return (
    <ModalShell role="alertdialog" label={title} onClose={onRefuse}>
      <div className={styles.modal}>
        <h2>{title}</h2>
        <p>{importMode ? "불러오기" : "사진 읽기(OCR)"} 기능을 이용하면 사용자의 데이터가 수집될 수 있습니다.</p>
        <p>
          {importMode
            ? "올린 파일의 글자는 읽기를 위해 외부 AI 서비스로 전송됩니다. 원본 파일은 읽는 동안만 암호화해 보관하고, 읽은 결과는 암호화해 저장합니다."
            : "올린 사진은 읽기를 위해 외부 AI 서비스로 전송되며, 서버에는 암호화해 저장합니다."}
        </p>
        <p>
          <label>
            <input type="checkbox" checked={checked} onChange={(e) => setChecked(e.target.checked)} /> 위 내용을 확인했으며 데이터 수집에
            동의합니다.
          </label>
        </p>
        <div className={styles.buttons} style={{ gap: 8 }}>
          <button className="btn" onClick={onRefuse}>
            거부
          </button>
          <button className="btn pri" disabled={!checked} onClick={onAgree}>
            동의하고 계속
          </button>
        </div>
      </div>
    </ModalShell>
  );
}

// 동의하기 전에는 빈 화면에 창만 띄운다. 거부하면 처음 화면으로 보낸다.
export function OcrConsentGate({ importMode = false, children }) {
  const router = useRouter();
  const [agreed, setAgreed] = useState(() => allowed);
  useEffect(() => {
    allowed = false; // 한 번 들어왔으면 다음에는 다시 묻는다
  }, []);
  return agreed ? children : <OcrConsentModal importMode={importMode} onAgree={() => setAgreed(true)} onRefuse={() => router.replace("/")} />;
}
