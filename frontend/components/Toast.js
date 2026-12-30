"use client";

import { createContext, useCallback, useContext, useRef, useState } from "react";
import styles from "./Toast.module.css";

// 화면 아래에 잠깐 뜨는 알림. 어느 화면에서든 useToast()로 쓴다.
const ToastContext = createContext(() => {});

export function ToastProvider({ children }) {
  const [toast, setToast] = useState(null);
  const timer = useRef(null);
  const count = useRef(0);

  const show = useCallback((message, kind = "info") => {
    clearTimeout(timer.current);
    setToast({ message, kind, id: ++count.current }); // 같은 말을 연달아 내도 새 알림으로 읽히게 번호를 붙인다
    timer.current = setTimeout(() => setToast(null), kind === "error" ? 5000 : 2500);
  }, []);

  // 스크린 리더는 이미 화면에 있던 알림 영역의 내용이 바뀔 때 읽는다. 그래서 두 영역(일반 알림 status, 오류 alert)은 항상 두고 알림만 넣고 뺀다.
  const bubble = (kind) =>
    toast && (toast.kind === "error") === (kind === "error") && (
      <div key={toast.id} className={`${styles.toast} ${kind === "error" ? styles.error : ""}`}>
        {toast.message}
      </div>
    );

  return (
    <ToastContext.Provider value={show}>
      {children}
      <div role="status">{bubble("info")}</div>
      <div role="alert">{bubble("error")}</div>
    </ToastContext.Provider>
  );
}

export const useToast = () => useContext(ToastContext);
