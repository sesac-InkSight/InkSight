"use client";

import { useCallback, useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import NoticeText from "@/components/NoticeText";
import Pager from "@/components/Pager";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api, priorityOf } from "@/lib/api";
import styles from "./notices.module.css";

// 공지 한 줄. 누르면 내용이 펼쳐진다.
function NoticeRow({ n, open, onToggle }) {
  const p = priorityOf(n.priority);
  const edited = n.updatedAt && n.updatedAt !== n.createdAt;
  return (
    <article id={`notice-${n.id}`} className={`${styles.item} ${open ? styles.open : ""}`}>
      <button className={styles.itemHead} onClick={onToggle} aria-expanded={open}>
        <span className={`${styles.badge} tone-${n.priority}`}>{p.label}</span>
        <span className={styles.title}>{n.title}</span>
        <span className={styles.date}>{n.createdAt.slice(0, 10)}</span>
        <span className={styles.chev} aria-hidden="true">
          ›
        </span>
      </button>
      {/* 항상 그려 두고 높이만 0 ↔ 내용 높이로 ease-out 전환한다(아코디언) */}
      <div className={styles.panel} aria-hidden={!open}>
        <div className={styles.panelInner}>
          <div className={styles.body}>
            <NoticeText text={n.text} />
            <div className={styles.meta}>
              작성 {n.createdAt}
              {edited && ` · 수정 ${n.updatedAt}`}
            </div>
          </div>
        </div>
      </div>
    </article>
  );
}

// 공지사항(누구나). 중요도가 높은 것(1 긴급)부터, 같은 중요도는 최근 것부터 보인다.
// 주소 끝에 #notice-번호가 있으면(처음 화면 공지 띠에서 들어옴) 그 공지를 펼쳐서 보여 준다.
export default function NoticesPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [open, setOpen] = useState(null);
  const [pinned, setPinned] = useState(null);
  const [error, setError] = useState("");
  const toast = useToast();

  const next = useLatest();
  const load = useCallback(async () => {
    const fresh = next();
    try {
      const res = await api.listNotices(page);
      if (!fresh()) return;
      setData(res);
      setError("");
    } catch (e) {
      if (fresh()) setError(e.message);
    }
  }, [page]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    load();
  }, [load]);

  useEffect(() => {
    const m = /^#notice-(\d+)$/.exec(window.location.hash);
    if (!m) return;
    const id = Number(m[1]);
    setOpen(id);
    api
      .getNotice(id)
      .then(setPinned)
      .catch((e) => toast(e.message, "error")); // 지워진 공지의 링크면 왜 안 펼쳐지는지 알린다
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  // 들어온 공지가 이 쪽 목록에 있으면 그 자리로 스크롤, 없으면 맨 위에 따로 보여 준다
  const pinnedInList = pinned && data?.items.some((n) => n.id === pinned.id);
  useEffect(() => {
    if (pinned && pinnedInList) {
      document.getElementById(`notice-${pinned.id}`)?.scrollIntoView({ block: "center" });
    }
  }, [pinned, pinnedInList]);

  const toggle = (id) => setOpen(open === id ? null : id);

  return (
    <>
      <TopBar />
      <main id="main">
        <section className={styles.hero}>
          <p className={styles.eyebrow}>NOTICE</p>
          <h1>InkSight 공지사항</h1>
          <p className={styles.lead}>서비스 소식, 점검 일정, 기능 변경을 가장 먼저 알려 드립니다.</p>
          <p className={styles.sub}>
            중요한 공지가 위에 보입니다. 궁금한 점은 오른쪽 아래 [문의하기]로 남겨 주세요.
          </p>
          <ul className={styles.legend} aria-label="중요도 구분">
            {[1, 2, 3, 4].map((v) => (
              <li key={v}>
                <span className={`${styles.dot} tone-${v}`} />
                {priorityOf(v).label}
              </li>
            ))}
          </ul>
        </section>

        <div className={styles.wrap}>
          {error && <div className="error" role="alert">{error}</div>}
          {pinned && !pinnedInList && (
            <div className={styles.list}>
              <NoticeRow n={pinned} open={open === pinned.id} onToggle={() => toggle(pinned.id)} />
            </div>
          )}
          <div className={styles.list}>
            {data?.items.map((n) => (
              <NoticeRow key={n.id} n={n} open={open === n.id} onToggle={() => toggle(n.id)} />
            ))}
            {data && data.items.length === 0 && <div className={styles.empty}>아직 공지사항이 없습니다.</div>}
            {!data && !error && <div className={styles.empty}>불러오는 중…</div>}
          </div>
          <Pager data={data} page={page} setPage={setPage} />
        </div>
      </main>
    </>
  );
}
