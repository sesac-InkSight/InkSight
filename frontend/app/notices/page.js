"use client";

import { useCallback, useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import Pager from "@/components/Pager";
import { api, priorityOf } from "@/lib/api";
import styles from "@/components/Board.module.css";

// 공지사항(누구나). 중요도가 높은 것(1 긴급)부터, 같은 중요도는 최근 것부터 보인다.
export default function NoticesPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [open, setOpen] = useState(null);
  const [error, setError] = useState("");

  const load = useCallback(async () => {
    try {
      setData(await api.listNotices(page));
      setError("");
    } catch (e) {
      setError(e.message);
    }
  }, [page]);

  useEffect(() => {
    load();
  }, [load]);

  return (
    <>
      <TopBar />
      <main className={`wrap ${styles.narrow}`}>
        <div className={styles.head}>
          <h1>공지사항</h1>
        </div>
        {error && <div className="error">{error}</div>}
        <div className="sec">
          {data?.items.map((n) => {
            const p = priorityOf(n.priority);
            return (
              <div key={n.id} className={styles.item}>
                <button className={styles.itemHead} onClick={() => setOpen(open === n.id ? null : n.id)}>
                  <span className={`pill ${p.pill}`}>{p.label}</span>
                  <span className={styles.title}>{n.title}</span>
                  <span className="ex">{n.createdAt}</span>
                </button>
                {open === n.id && <p className={styles.body}>{n.text}</p>}
              </div>
            );
          })}
          {data && data.items.length === 0 && <div className={styles.empty}>아직 공지사항이 없습니다.</div>}
        </div>
        <Pager data={data} page={page} setPage={setPage} />
      </main>
    </>
  );
}
