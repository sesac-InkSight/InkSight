"use client";

import { useEffect, useId, useState } from "react";
import { api } from "@/lib/api";
import styles from "./HospitalInput.module.css";

// 병원 이름 텍스트 필드. 글자를 치면 병원 목록에서 추천이 뜨고, 위아래 키 + Enter나 클릭으로 고른다.
// 추천에 없는 이름도 그대로 쓸 수 있다. value/onChange는 문자열이고 나머지 props는 input에 넘긴다.
export default function HospitalInput({ value, onChange, ...props }) {
  const [hospitals, setHospitals] = useState([]);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const listId = useId(); // 입력칸이 어느 목록·항목을 가리키는지 스크린 리더에 알려 주는 번호

  // 병원 이름을 칠 때마다 목록을 다시 찾는다(외부 병원 API로 바꿔도 이 화면은 그대로)
  useEffect(() => {
    const t = setTimeout(() => {
      api
        .searchHospitals(value.trim(), 30)
        .then(setHospitals)
        .catch(() => setHospitals([]));
    }, 200);
    return () => clearTimeout(t);
  }, [value]);

  const showList = open && value.trim() && hospitals.length > 0;

  const pick = (h) => {
    onChange(h.name);
    setOpen(false);
  };

  const onKeyDown = (e) => {
    // 한글 조합 중 방향키는 키 이벤트가 두 번 와서 한 칸을 건너뛰므로, 조합 중 이벤트는 무시한다
    if (!showList || e.nativeEvent.isComposing || e.keyCode === 229) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      const d = e.key === "ArrowDown" ? 1 : -1;
      setActive((i) => (i + d + hospitals.length) % hospitals.length);
    } else if (e.key === "Enter" && active >= 0) {
      e.preventDefault(); // 고른 항목이 있을 때만 폼 전송을 막는다
      pick(hospitals[active]);
    } else if (e.key === "Escape") {
      e.stopPropagation(); // 추천만 닫고 문의 창은 그대로 둔다
      setOpen(false);
    }
  };

  return (
    <div className={styles.combo}>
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
          {hospitals.map((h, i) => (
            <li
              key={h.name + h.region}
              ref={(el) => i === active && el?.scrollIntoView({ block: "nearest" })}
              id={`${listId}-${i}`}
              role="option"
              aria-selected={i === active}
              className={i === active ? styles.sel : ""}
              onMouseDown={(e) => {
                e.preventDefault();
                pick(h);
              }}
            >
              {h.name} <span>{h.region}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
