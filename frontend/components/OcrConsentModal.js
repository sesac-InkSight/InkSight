"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import ModalShell from "@/components/ModalShell";
import { api } from "@/lib/api";
import styles from "./OcrUnavailableModal.module.css";

export default function OcrConsentModal({ onAgree, onRefuse }) {
  const [checked, setChecked] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);
  const title = "개인정보 수집 동의";

  // 서버에 저장된 뒤에야 넘어간다
  const agree = async () => {
    setSaving(true);
    setError(null);
    try {
      await api.agreeOcr();
      onAgree();
    } catch (e) {
      setError(e.message);
      setSaving(false);
    }
  };
  return (
    <ModalShell role="alertdialog" label={title} onClose={onRefuse}>
      <div className={styles.modal}>
        <h2>{title}</h2>
        {/* 동의는 한 번만 받으므로 사진 읽기와 불러오기에서 하는 일을 모두 적는다 */}
        <p>사진 읽기(OCR)와 불러오기 기능을 이용하면 사용자의 데이터가 수집될 수 있습니다.</p>
        <p>올린 사진과 파일의 글자는 읽기를 위해 외부 AI 서비스로 전송됩니다.</p>
        <p>사진과 읽은 결과는 암호화해 저장하고, 파일 원본은 읽는 동안만 암호화해 보관합니다.</p>
        <p>
          <label>
            <input type="checkbox" checked={checked} onChange={(e) => setChecked(e.target.checked)} /> 위 내용을 확인했으며 데이터 수집에
            동의합니다.
          </label>
        </p>
        {error && <p role="alert">{error}</p>}
        <div className={styles.buttons} style={{ gap: 8 }}>
          <button className="btn" onClick={onRefuse}>
            거부
          </button>
          <button className="btn pri" disabled={!checked || saving} onClick={agree}>
            동의하고 계속
          </button>
        </div>
      </div>
    </ModalShell>
  );
}

// 동의한 적이 없으면 빈 화면에 창만 띄운다. 거부하면 처음 화면으로 보낸다.
export function OcrConsentGate({ children }) {
  const router = useRouter();
  const [agreed, setAgreed] = useState(null); // null: 동의했는지 확인하는 중
  useEffect(() => {
    api
      .getOcrStatus()
      .then((s) => setAgreed(!!s.consented))
      .catch(() => setAgreed(false));
  }, []);
  if (agreed === null) return null;
  return agreed ? children : <OcrConsentModal onAgree={() => setAgreed(true)} onRefuse={() => router.replace("/")} />;
}
