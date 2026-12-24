"use client";

import { useState } from "react";
import ModalShell from "@/components/ModalShell";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "./ReplaceWordsModal.module.css";

// 검사 반응(response)과 질문 단계 답변(reason)에 든 단어를 한꺼번에 바꾸는 창.
// 확인을 누르면 PATCH /api/record/words로 보내고, 끝나면 onDone(바뀐 반응 수)을 부른다.
// allowEmpty: 단어를 하나도 안 넣고 확인해도 서버 호출 없이 onDone(0)을 부른다(Word 저장 뒤 화면을 옮기는 길목에서 쓴다).
export default function ReplaceWordsModal({ examId, onClose, onDone, allowEmpty = false }) {
  const toast = useToast();
  const [words, setWords] = useState([{ from: "", to: "" }]);
  const [sending, setSending] = useState(false);

  const edit = (i, patch) => setWords(words.map((w, j) => (j === i ? { ...w, ...patch } : w)));

  const send = async () => {
    const list = words.map((w) => ({ from: w.from.trim(), to: w.to.trim() })).filter((w) => w.from);
    if (list.length === 0) {
      if (allowEmpty) onDone(0);
      else toast("바꿀 단어를 입력해 주세요.", "error");
      return;
    }
    setSending(true);
    try {
      const r = await api.saveReplaceWords(examId, list);
      onDone(r.replaced);
    } catch (err) {
      toast(err.message, "error");
      setSending(false); // 입력은 남겨 두고 창에 머문다
    }
  };

  return (
    <ModalShell label="대체할 단어 입력" onClose={sending ? undefined : onClose}>
      <div className={styles.modal}>
        <h2>대체할 단어 입력</h2>
        <p>검사 기록의 반응과 질문 단계 답변에서 해당 단어를 모두 찾아 바꿉니다.</p>
        <ul className={styles.words}>
          {words.map((w, i) => (
            <li key={i}>
              <input className="input" aria-label={`바꿀 단어 ${i + 1}`} autoFocus={i === 0} value={w.from} onChange={(e) => edit(i, { from: e.target.value })} />
              <span>을(를)</span>
              <input className="input" aria-label={`바꾼 뒤 단어 ${i + 1}`} value={w.to} onChange={(e) => edit(i, { to: e.target.value })} />
              <span>(으)로 바꿔주세요.</span>
              <button
                className="btn sm"
                aria-label="이 줄 지우기"
                disabled={words.length === 1}
                onClick={() => setWords(words.filter((_, j) => j !== i))}
              >
                ✕
              </button>
            </li>
          ))}
        </ul>
        <div className={styles.buttons}>
          <button className={`btn sm ${styles.add}`} onClick={() => setWords([...words, { from: "", to: "" }])}>
            + 추가
          </button>
          <button className="btn" disabled={sending} onClick={onClose}>
            취소
          </button>
          <button className="btn pri" disabled={sending} onClick={send}>
            확인
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
