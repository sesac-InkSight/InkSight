"use client";

import { useEffect, useState } from "react";
import ModalShell from "@/components/ModalShell";
import styles from "./AiProgress.module.css";

// 대기 시간은 짐작한 값이라 10초 단위로 올려 보여 준다
function waitText(ms) {
  const sec = Math.ceil(ms / 10000) * 10;
  if (sec <= 0) return "곧 시작";
  const min = Math.floor(sec / 60);
  return `약 ${[min && `${min}분`, sec % 60 && `${sec % 60}초`].filter(Boolean).join(" ")}`;
}

function Queue({ running, ahead, waitMs }) {
  return (
    <>
      <dl className={styles.queue}>
        <div>
          <dt>지금 분석 중</dt>
          <dd>{running}명</dd>
        </div>
        <div>
          <dt>내 앞 대기</dt>
          <dd aria-live="polite">{ahead}명</dd>
          <dd className={styles.note}>내 순서 {ahead + 1}번째</dd>
        </div>
        <div>
          <dt>예상 대기 시간</dt>
          <dd>{waitText(waitMs)}</dd>
          <dd className={styles.note}>앞의 분석에 따라 달라질 수 있음</dd>
        </div>
      </dl>
      <p className={styles.note}>차례가 되면 자동으로 분석을 시작합니다.</p>
    </>
  );
}

// 막대는 끝난 반응 수로만 채운다. 남은 시간은 알 수 없어 보여 주지 않는다
function Count({ done, total }) {
  const left = total - done;
  return (
    <>
      <div
        className={styles.bar}
        role="progressbar"
        aria-valuemin={0}
        aria-valuemax={total}
        aria-valuenow={done}
        aria-valuetext={`반응 ${total}개 중 ${done}개 완료`}
      >
        <div className={styles.fill} style={{ width: `${total ? (done / total) * 100 : 0}%` }} />
      </div>
      <strong className={styles.now}>{total}개 중 {done}개 완료</strong>
      <p className={styles.note}>
        {left > 1 ? "약 30초 ~ 1분 걸립니다." : left === 1 ? "마지막 1개를 분석하고 있습니다." : "결과를 저장하고 있습니다."}
      </p>
    </>
  );
}

// AI가 일하는 동안 띄우는 진행 창. 닫기 버튼은 없고 끝나면 부른 쪽에서 닫는다. since는 아래 값을 받은 시각(Date.now())이다.
// - ahead(내 앞에서 기다리는 수)가 있으면 차례를 기다리는 중이다. running은 분석 중인 수, waitMs는 시작까지 예상 시간
// - total이 있으면 끝난 수(done)를 센다. 없으면 AI를 한 번만 부르는 일이라 since부터 지난 시간을 보여 준다
export default function AiProgress({ title, since, done, total, running, ahead, waitMs }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 500);
    return () => clearInterval(timer);
  }, []);
  const passed = Math.max(0, now - since);
  const heading = ahead != null ? "분석 차례를 기다리고 있습니다" : title;

  return (
    <ModalShell label={heading}>
      <div className={styles.box}>
        <h2>{heading}</h2>
        {ahead != null ? (
          <Queue running={running} ahead={ahead} waitMs={waitMs - passed} />
        ) : total != null ? (
          <Count done={done} total={total} />
        ) : (
          <>
            <strong className={styles.now}>작성 중 · {Math.floor(passed / 1000)}초 지남</strong>
            <p className={styles.note}>보통 30초 안팎 걸립니다.</p>
          </>
        )}
        <p className={styles.note}>창을 닫거나 새로 고치지 말고 기다려 주세요.</p>
      </div>
    </ModalShell>
  );
}
