"use client";

import { useEffect, useId, useState } from "react";
import { api } from "@/lib/api";
import styles from "./HospitalInput.module.css";

// 내담자 코드·이름 검색창. 글자를 치면 저장된 내담자 코드와 이름에서 추천이 뜨고,
// 위아래 키 + Enter나 클릭으로 고르면 onPick(추천어)을 부른다(고른 것으로 바로 검색한다).
// 추천에 없는 글자도 그대로 검색할 수 있다. value/onChange는 문자열이고 나머지 props는 input에 넘긴다.
export default function ExamSearchInput({ value, onChange, onPick, ...props }) {
  const [items, setItems] = useState([]);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const listId = useId(); // 입력칸이 어느 목록·항목을 가리키는지 스크린 리더에 알려 주는 번호

  useEffect(() => {
    const q = value.trim();
    if (!q) {
      setItems([]);
      return;
    }
    let stale = false;
    const t = setTimeout(() => {
      api
        .suggestExams(q)
        .then((r) => !stale && setItems(r))
        .catch(() => !stale && setItems([]));
    }, 200);
    return () => {
      stale = true;
      clearTimeout(t);
    };
  }, [value]);

  const showList = open && value.trim() && items.length > 0;

  const pick = (s) => {
    onChange(s.text);
    setOpen(false);
    setActive(-1);
    onPick?.(s.text);
  };

  const onKeyDown = (e) => {
    // 한글 조합 중 방향키는 키 이벤트가 두 번 와서 한 칸을 건너뛰므로, 조합 중 이벤트는 무시한다
    if (!showList || e.nativeEvent.isComposing || e.keyCode === 229) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      const d = e.key === "ArrowDown" ? 1 : -1;
      setActive((i) => (i + d + items.length) % items.length);
    } else if (e.key === "Enter" && active >= 0) {
      e.preventDefault(); // 고른 항목이 있을 때만 폼 전송을 막는다
      pick(items[active]);
    } else if (e.key === "Escape") {
      setOpen(false);
    }
  };

  return (
    <div className={styles.combo} style={{ flex: 1 }}>
      <input
        autoComplete="off"
        {...props}
        value={value}
        onChange={(e) => {
          onChange(e.target.value);
          setOpen(true);
          setActive(-1);
        }}
        onKeyDown={onKeyDown}
        onBlur={() => setOpen(false)}
        role="combobox"
        aria-autocomplete="list"
        aria-expanded={!!showList}
        aria-controls={showList ? listId : undefined}
        aria-activedescendant={showList && active >= 0 ? `${listId}-${active}` : undefined}
      />
      {showList && (
        <ul id={listId} role="listbox" className={styles.suggest}>
          {items.map((s, i) => (
            <li
              key={s.kind + s.text}
              ref={(el) => i === active && el?.scrollIntoView({ block: "nearest" })}
              id={`${listId}-${i}`}
              role="option"
              aria-selected={i === active}
              className={i === active ? styles.sel : ""}
              onMouseDown={(e) => {
                e.preventDefault();
                pick(s);
              }}
            >
              {s.text} <span>{s.kind === "code" ? "내담자 코드" : "이름"}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
