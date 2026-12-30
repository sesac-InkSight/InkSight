"use client";

import { useEffect, useRef } from "react";
import styles from "./ModalShell.module.css";

const FOCUSABLE = 'a[href],button:not([disabled]),input:not([disabled]),select:not([disabled]),textarea:not([disabled]),[tabindex]:not([tabindex="-1"])';

// 창이 떠 있는 동안의 키보드 동작: ① 열릴 때 창 안으로 포커스를 옮기고 닫히면 원래 자리로 돌려놓는다,
// ② Tab이 창 밖으로 나가지 못하게 가둔다, ③ Esc를 누르면 onClose를 부른다(onClose가 없으면 Esc는 건드리지 않는다).
export function useModalBehavior(ref, onClose) {
  const closeRef = useRef(onClose);
  closeRef.current = onClose;

  useEffect(() => {
    const root = ref.current;
    if (!root) return;
    const before = document.activeElement;
    const focusables = () => [...root.querySelectorAll(FOCUSABLE)].filter((el) => el.offsetParent !== null);
    if (!root.contains(document.activeElement)) (focusables()[0] || root).focus();

    const onKey = (e) => {
      if (e.key === "Escape") {
        // 추천 목록이 열린 입력칸의 Esc는 목록만 닫는 것이라 그 입력칸(SuggestInput)에 맡긴다
        if (e.target.matches?.('[role="combobox"][aria-expanded="true"]')) return;
        if (closeRef.current && !e.isComposing) {
          e.preventDefault();
          e.stopPropagation(); // 뒤에 깔린 화면의 Esc 처리(예: 문의 창)가 같이 반응하지 않게
          closeRef.current();
        }
        return;
      }
      if (e.key !== "Tab") return;
      const list = focusables();
      if (list.length === 0) {
        e.preventDefault();
        root.focus();
        return;
      }
      const first = list[0];
      const last = list[list.length - 1];
      if (!root.contains(document.activeElement)) {
        e.preventDefault();
        first.focus();
      } else if (e.shiftKey && document.activeElement === first) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
      }
    };
    document.addEventListener("keydown", onKey, true); // 캡처 단계: 화면 쪽 키 처리보다 먼저 받는다
    return () => {
      document.removeEventListener("keydown", onKey, true);
      if (before && before.isConnected) before.focus();
    };
  }, [ref]);
}

// 모달 바깥 틀(어두운 배경, 모양은 ModalShell.module.css 하나). 나머지 속성(예: 배경을 눌러 닫는 onMouseDown)은 그대로 넘긴다.
export default function ModalShell({ role = "dialog", label, onClose, children, ...rest }) {
  const ref = useRef(null);
  useModalBehavior(ref, onClose);
  return (
    <div ref={ref} tabIndex={-1} style={{ outline: "none" }} className={styles.backdrop} role={role} aria-modal="true" aria-label={label} {...rest}>
      {children}
    </div>
  );
}

// 화면 전체에 단축키(예: 카드 넘기기 방향키)가 있을 때, 모달이 떠 있으면 그 단축키를 쓰지 않게 확인한다
export const modalOpen = () => typeof document !== "undefined" && !!document.querySelector('[aria-modal="true"]');
