"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { api, priorityOf } from "@/lib/api";
import styles from "./NoticeBanner.module.css";

// 상단 막대 바로 아래 띠: 가장 최근에 쓴 공지 1개. 색은 중요도(1 긴급 ~ 4 참고)에 따라 다르다.
export default function NoticeBanner() {
  const [notice, setNotice] = useState(null);

  useEffect(() => {
    api
      .latestNotice()
      .then(setNotice)
      .catch(() => setNotice(null));
  }, []);

  if (!notice) return null;
  const p = priorityOf(notice.priority);
  return (
    <div className={`${styles.band} ${styles[`p${notice.priority}`] || ""}`} role="status">
      <Link href={`/notices#notice-${notice.id}`} className={styles.inner}>
        <span className={styles.badge}>{p.label}</span>
        <span className={styles.title}>{notice.title}</span>
        <span className={styles.date}>{notice.createdAt.slice(0, 10)}</span>
        <span className={styles.more}>자세히 보기 ›</span>
      </Link>
    </div>
  );
}
