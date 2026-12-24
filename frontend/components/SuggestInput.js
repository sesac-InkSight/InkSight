"use client";

import { useEffect, useId, useRef, useState } from "react";
import styles from "./SuggestInput.module.css";

// 추천이 뜨는 글자 입력칸. 글자를 치면 search(글자)로 추천을 찾아 목록에 보이고, 위아래 키 + Enter나 클릭으로 고른다.
// 추천에 없는 글자도 그대로 쓸 수 있다. value/onChange는 문자열이고, 고르면 onChange(toText(항목))에 이어 onSelect(항목)을 부른다.
// toNote는 항목 오른쪽에 작게 붙는 설명, getKey는 항목의 고유 키. 나머지 props는 input에 넘긴다.
// 스크린 리더가 목록과 고른 항목을 읽도록 combobox/listbox 속성을 단다.
export default function SuggestInput({ value, onChange, search, toText, toNote, getKey, onSelect, wrapStyle, ...props }) {
  const [items, setItems] = useState([]);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const listId = useId(); // 입력칸이 어느 목록·항목을 가리키는지 스크린 리더에 알려 주는 번호
  const searchRef = useRef(search);
  searchRef.current = search;

  // 글자를 칠 때마다 추천을 다시 찾는다(바꿔 칠 때 앞선 요청의 늦은 응답은 버린다)
  useEffect(() => {
    const q = value.trim();
    if (!q) {
      setItems([]);
      return;
    }
    let stale = false;
    const t = setTimeout(() => {
      searchRef
        .current(q)
        .then((r) => !stale && setItems(r))
        .catch(() => !stale && setItems([]));
    }, 200);
    return () => {
      stale = true;
      clearTimeout(t);
    };
  }, [value]);

  const showList = open && value.trim() && items.length > 0;

  const pick = (item) => {
    onChange(toText(item));
    setOpen(false);
    setActive(-1);
    onSelect?.(item);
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
      e.stopPropagation(); // 추천만 닫고 문의 창 같은 바깥 창은 그대로 둔다
      setOpen(false);
    }
  };

  return (
    <div className={styles.combo} style={wrapStyle}>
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
      {/* 글자를 친 뒤에만 추천을 보여 준다(클릭만으로는 안 뜸) */}
      {showList && (
        <ul id={listId} role="listbox" className={styles.suggest}>
          {items.map((item, i) => (
            <li
              key={getKey(item)}
              id={`${listId}-${i}`}
              role="option"
              aria-selected={i === active}
              ref={(el) => i === active && el?.scrollIntoView({ block: "nearest" })}
              className={i === active ? styles.sel : ""}
              onMouseDown={(e) => {
                e.preventDefault();
                pick(item);
              }}
            >
              {toText(item)} <span>{toNote(item)}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
