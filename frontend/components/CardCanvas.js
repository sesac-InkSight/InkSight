"use client";

import { useId, useRef, useState } from "react";
import styles from "./CardCanvas.module.css";

// 카드 그림 위에 타원(동그라미)을 그린다. 좌표는 그림 크기 기준 0~1 값으로 주고받는다.
// marks: [{ center_x, center_y, radius_x, radius_y, label }], wholeLabel: 전체(W)일 때 표시할 글자
// compact: 표 안의 작은 그림. 테두리 여백과 번호 크기를 줄인다.
// 마우스·터치로 끌어서 그리는 것 말고도 키보드로 그릴 수 있다: 그림에 Tab으로 들어와 방향키로 십자 표시를 옮기고(Shift는 크게),
// Enter로 시작점을 정한 뒤 방향키로 끝점까지 옮겨 Enter로 끝낸다. Esc는 그리던 것을 취소한다.
export default function CardCanvas({ src, alt, width = 300, marks = [], wholeLabel = null, editable = false, compact = false, onDraw }) {
  const boxRef = useRef(null);
  const [start, setStart] = useState(null);
  const [draft, setDraft] = useState(null);
  const [cursor, setCursor] = useState(null); // 키보드로 그릴 때 십자 표시 위치(0~1). 그림에 포커스가 없으면 null
  const [note, setNote] = useState(""); // 키보드 조작 결과를 스크린 리더에 알리는 글
  const hintId = useId();

  const point = (e) => {
    const r = boxRef.current.getBoundingClientRect();
    return {
      x: Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)),
      y: Math.min(1, Math.max(0, (e.clientY - r.top) / r.height)),
    };
  };

  const toEllipse = (a, b) => ({
    center_x: (a.x + b.x) / 2,
    center_y: (a.y + b.y) / 2,
    radius_x: Math.abs(b.x - a.x) / 2,
    radius_y: Math.abs(b.y - a.y) / 2,
  });

  const onPointerDown = (e) => {
    if (!editable) return;
    e.preventDefault();
    e.currentTarget.setPointerCapture(e.pointerId);
    const p = point(e);
    setStart(p);
    setDraft(toEllipse(p, p));
  };

  const onPointerMove = (e) => {
    if (!start) return;
    setDraft(toEllipse(start, point(e)));
  };

  // 너무 작은 동그라미는 실수로 누른 것으로 본다
  const finish = (a, b) => {
    const shape = toEllipse(a, b);
    setStart(null);
    setDraft(null);
    const ok = shape.radius_x > 0.015 && shape.radius_y > 0.015 && !!onDraw;
    if (ok) onDraw(shape);
    return ok;
  };

  const onPointerUp = (e) => {
    if (start) finish(start, point(e));
  };

  const cancel = () => {
    setStart(null);
    setDraft(null);
  };

  const onKeyDown = (e) => {
    if (!editable || !cursor) return;
    const step = e.shiftKey ? 0.1 : 0.02;
    const d = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[e.key];
    if (d) {
      e.preventDefault();
      e.stopPropagation(); // 화면 전체의 ←, → 카드 넘기기와 위아래 스크롤이 같이 일어나지 않게
      const next = { x: Math.min(1, Math.max(0, cursor.x + d[0])), y: Math.min(1, Math.max(0, cursor.y + d[1])) };
      setCursor(next);
      if (start) setDraft(toEllipse(start, next));
    } else if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      if (!start) {
        setStart(cursor);
        setDraft(toEllipse(cursor, cursor));
        setNote("시작점을 정했습니다. 방향키로 끝점까지 옮기고 Enter를 누르세요.");
      } else {
        setNote(finish(start, cursor) ? "반응 영역을 표시했습니다." : "표시가 너무 작아 취소했습니다.");
      }
    } else if (e.key === "Escape" && start) {
      e.stopPropagation();
      cancel();
      setNote("표시를 취소했습니다.");
    }
  };

  return (
    <div className={`${styles.box} ${compact ? styles.compact : ""} ${wholeLabel ? styles.wholeOn : ""}`} style={{ width, maxWidth: "100%" }}>
      <div
        ref={boxRef}
        className={`${styles.stage} ${editable ? styles.editable : ""} ${wholeLabel ? styles.tint : ""}`}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerUp}
        onPointerCancel={cancel}
        {...(editable && {
          tabIndex: 0,
          role: "group",
          "aria-label": "카드 그림, 반응 영역 표시",
          "aria-describedby": hintId,
          onKeyDown,
          // 마우스로 눌러 생긴 포커스에는 십자 표시를 띄우지 않는다(키보드로 들어왔을 때만)
          onFocus: (e) => e.currentTarget.matches(":focus-visible") && setCursor((c) => c ?? { x: 0.5, y: 0.5 }),
          onBlur: () => {
            setCursor(null);
            cancel();
          },
        })}
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={src} alt={alt} draggable={false} className={styles.img} />
        <svg className={styles.svg} viewBox="0 0 1 1" preserveAspectRatio="none" aria-hidden="true">
          {marks.map((m, i) => (
            <ellipse key={i} cx={m.center_x} cy={m.center_y} rx={m.radius_x} ry={m.radius_y} className={styles.ellipse} />
          ))}
          {cursor && (
            <path
              d={`M${cursor.x - 0.03} ${cursor.y}H${cursor.x + 0.03}M${cursor.x} ${cursor.y - 0.03}V${cursor.y + 0.03}`}
              className={styles.cursor}
            />
          )}
          {draft && (
            <ellipse cx={draft.center_x} cy={draft.center_y} rx={draft.radius_x} ry={draft.radius_y} className={`${styles.ellipse} ${styles.draft}`} />
          )}
        </svg>
        {marks.map((m, i) =>
          m.label ? (
            <span
              key={i}
              className={styles.num}
              style={{ left: `${Math.min(96, (m.center_x + m.radius_x * 0.75) * 100)}%`, top: `${Math.min(94, (m.center_y + m.radius_y * 0.75) * 100)}%` }}
            >
              {m.label}
            </span>
          ) : null,
        )}
        {wholeLabel && <span className={styles.whole}>{wholeLabel}</span>}
      </div>
      {editable && (
        <>
          <span id={hintId} className={styles.sr}>
            방향키로 십자 표시를 옮기고 Enter로 시작점과 끝점을 정합니다. Shift를 누르면 크게 움직이고 Esc는 취소합니다.
          </span>
          <span className={styles.sr} role="status">
            {note}
          </span>
        </>
      )}
    </div>
  );
}
