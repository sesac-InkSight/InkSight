"use client";

import { useState } from "react";
import ModalShell from "@/components/ModalShell";
import styles from "./OcrUnavailableModal.module.css";

export default function EnvWarningModal({ required, added }) {
  const [open, setOpen] = useState(true);
  if (!open) return null;
  const close = () => setOpen(false);
  const title = "환경 변수가 빠졌습니다";
  return (
    <ModalShell role="alertdialog" label={title} onClose={close}>
      <div className={styles.modal} style={{ maxWidth: 760, maxHeight: "85vh", overflowY: "auto" }}>
        <h2>{title}</h2>
        {required.length > 0 && (
          <>
            <p>
              <strong>꼭 필요해요</strong> (지금 켠 기능이 동작하지 않을 수 있어요)
            </p>
            <ul>
              {required.map((r) => (
                <li key={r.name}>
                  <code>{r.name}</code> {r.desc && `: ${r.desc}`}
                  <br />→ {r.file}에 추가 ({r.why})
                </li>
              ))}
            </ul>
          </>
        )}
        {added.map((g) => (
          <div key={g.file}>
            <p>
              <strong>{g.file}에 없는 이름</strong> (예시 파일에는 있어요. 비워 둬도 되면 이름만 적어 주세요)
            </p>
            <ul style={{ overflowWrap: "anywhere", fontSize: 13, lineHeight: 1.7 }}>
              {g.vars.map((v) => (
                <li key={v.name}>
                  <code>{v.name}</code> {v.desc && `: ${v.desc}`}
                </li>
              ))}
            </ul>
          </div>
        ))}
        <p>고친 뒤에는 서버를 다시 켜 주세요. 이 창은 개발 서버에서만 떠요.</p>
        <div className={styles.buttons}>
          <button className="btn pri" onClick={close}>
            닫기
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
