"use client";

import { useRef, useState } from "react";
import styles from "./CardCanvas.module.css";

// 카드 그림 위에 타원(동그라미)을 그린다. 좌표는 그림 크기 기준 0~1 값으로 주고받는다.
// marks: [{ center_x, center_y, radius_x, radius_y }], 번호(label)는 그린 순서대로 1부터 붙인다. wholeLabel: 전체(W)일 때 표시할 글자
// compact: 표 안의 작은 그림. 테두리 여백과 번호 크기를 줄인다.
export default function CardCanvas({ src, alt, width = 300, marks = [], wholeLabel = null, editable = false, compact = false, onDraw }) {
  const boxRef = useRef(null);
  const [start, setStart] = useState(null);
  const [draft, setDraft] = useState(null);

  const shown = marks.map((m, i) => ({ ...m, label: i + 1 }));

  // 화면 읽기 프로그램용 설명: 타원 그림(svg)은 읽히지 않으므로 표시 개수와 전체(W) 여부를 그림 설명에 붙인다. 설명이 빈 장식용 그림은 그대로 둔다
  const description = alt ? `${alt}${wholeLabel ? `, 전체(${wholeLabel})` : ""}, 표시 ${marks.length}개` : alt;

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
    // 왼쪽 버튼(또는 터치·펜 접촉)의 첫 포인터만 그린다. 오른쪽 클릭은 버튼을 뗀 신호가 안 와 점선이 남고, 두 번째 손가락은 그리던 것을 덮어쓴다
    if (!editable || e.button !== 0 || !e.isPrimary) return;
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

  const onPointerUp = (e) => {
    if (!start) return;
    const shape = toEllipse(start, point(e));
    setStart(null);
    setDraft(null);
    // 너무 작은 동그라미는 실수로 누른 것으로 본다
    if (shape.radius_x > 0.015 && shape.radius_y > 0.015 && onDraw) {
      onDraw(shape);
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
        onPointerCancel={() => {
          setStart(null);
          setDraft(null);
        }}
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={src} alt={description} draggable={false} className={styles.img} />
        <svg className={styles.svg} viewBox="0 0 1 1" preserveAspectRatio="none" aria-hidden="true">
          {shown.map((m, i) => (
            <ellipse key={i} cx={m.center_x} cy={m.center_y} rx={m.radius_x} ry={m.radius_y} className={styles.ellipse} />
          ))}
          {draft && (
            <ellipse cx={draft.center_x} cy={draft.center_y} rx={draft.radius_x} ry={draft.radius_y} className={`${styles.ellipse} ${styles.draft}`} />
          )}
        </svg>
        {shown.map((m, i) => (
          <span
            key={i}
            className={styles.num}
            style={{ left: `${Math.min(96, (m.center_x + m.radius_x * 0.75) * 100)}%`, top: `${Math.min(94, (m.center_y + m.radius_y * 0.75) * 100)}%` }}
          >
            {m.label}
          </span>
        ))}
        {wholeLabel && <span className={styles.whole}>{wholeLabel}</span>}
      </div>
    </div>
  );
}
