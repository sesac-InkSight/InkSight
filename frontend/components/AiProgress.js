"use client";

import { useEffect, useState } from "react";
import ModalShell from "@/components/ModalShell";
import styles from "./AiProgress.module.css";

// 진행률은 예상 시간을 넘어도 끝났다는 알림이 오기 전까지 이 값을 넘지 않는다
const MAX_WHILE_RUNNING = 99;
// 시간만으로 짐작한 진행률은 이 값까지만 올린다(끝난 반응 수가 더 크면 그 값을 쓴다)
const TIME_CAP = 0.95;

// 대기 시간은 짐작한 값이라 10초 단위로 올려 보여 준다
function waitText(ms) {
  const sec = Math.ceil(ms / 10000) * 10;
  if (sec <= 0) return "곧 시작";
  const min = Math.floor(sec / 60);
  return `약 ${[min && `${min}분`, sec % 60 && `${sec % 60}초`].filter(Boolean).join(" ")}`;
}

// AI가 분석하는 동안 띄우는 진행 창. 닫기 버튼은 없고 분석이 끝나면 부른 쪽에서 닫는다.
// elapsedMs는 receivedAt(받은 시각, Date.now()) 기준의 지난 시간이고, 창이 열려 있는 동안 1초마다 이어서 센다.
// expectedMs가 없으면 아직 시작 전으로 본다. ahead(내 앞에서 기다리는 수)가 있으면 진행률 대신 대기 순서(waiting은 전체 대기 수)와
// 시작까지 예상 시간(waitMs)을 보여 준다. estimated면 실제 진행이 아니라 예상 시간 기준이라고 적는다.
export default function AiProgress({
  title, done, total, elapsedMs = 0, expectedMs, receivedAt, estimated = false, ahead, waiting, waitMs = 0,
}) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 500);
    return () => clearInterval(timer);
  }, []);

  const started = expectedMs != null;
  const elapsed = elapsedMs + Math.max(0, now - (receivedAt ?? now));
  const byTime = started && expectedMs > 0 ? Math.min(elapsed / expectedMs, TIME_CAP) : 0;
  const byCount = total ? done / total : 0;
  const percent = Math.min(MAX_WHILE_RUNNING, Math.floor(Math.max(byTime, byCount) * 100));
  const remainingSec = started ? Math.ceil(Math.max(0, expectedMs - elapsed) / 1000) : null;

  let timeText = "남은 시간을 계산하고 있습니다.";
  if (started) timeText = remainingSec > 0 ? `약 ${remainingSec}초 남음` : "거의 끝났습니다. 조금만 기다려 주세요.";

  if (ahead != null) {
    return (
      <ModalShell className={styles.backdrop} label="분석 차례를 기다리고 있습니다">
        <div className={styles.box}>
          <h2>분석 차례를 기다리고 있습니다</h2>
          <dl className={styles.queue}>
            <div>
              <dt>내 순서</dt>
              <dd aria-live="polite">{ahead + 1}번째</dd>
              <dd className={styles.note}>전체 {waiting}명 대기 중</dd>
            </div>
            <div>
              <dt>예상 대기 시간</dt>
              <dd>{waitText(waitMs - Math.max(0, now - (receivedAt ?? now)))}</dd>
              <dd className={styles.note}>앞의 분석에 따라 달라질 수 있음</dd>
            </div>
          </dl>
          <p className={styles.note}>
            차례가 되면 자동으로 분석을 시작합니다. 창을 닫거나 새로 고치지 말고 기다려 주세요.
          </p>
        </div>
      </ModalShell>
    );
  }

  return (
    <ModalShell className={styles.backdrop} label={title}>
      <div className={styles.box}>
        <h2>{title}</h2>
        <div
          className={styles.bar}
          role="progressbar"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={percent}
          aria-valuetext={`${percent}%, ${timeText}`}
        >
          <div className={styles.fill} style={{ width: `${percent}%` }} />
        </div>
        <div className={styles.row}>
          <strong className={styles.percent}>{percent}%</strong>
          <span aria-live="polite">{timeText}</span>
        </div>
        {total ? (
          <p className={styles.note}>
            반응 {total}개 중 {done}개 완료
          </p>
        ) : null}
        <p className={styles.note}>
          {estimated ? "지난 작성 시간을 바탕으로 한 예상 시간입니다. " : ""}
          창을 닫거나 새로 고치지 말고 기다려 주세요.
        </p>
      </div>
    </ModalShell>
  );
}
