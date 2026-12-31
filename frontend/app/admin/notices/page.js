"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import AdminFrame from "@/components/AdminFrame";
import Pager from "@/components/Pager";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api, PRIORITIES, priorityOf } from "@/lib/api";
import styles from "@/components/Board.module.css";

const EMPTY = { id: null, title: "", text: "", priority: 2 };

// 공지 관리: 쓰기·고치기·지우기. 중요도 1(긴급)이 가장 위에 보인다.
export default function AdminNoticesPage() {
  const toast = useToast();
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [form, setForm] = useState(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const opener = useRef(null); // 글 쓰는 칸을 연 버튼
  const open = (e, value) => {
    opener.current = e.currentTarget;
    setForm(value);
  };
  const newRef = useRef(null);
  const close = () => {
    flushSync(() => setForm(null));
    opener.current?.focus();
  };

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

  const save = async (e) => {
    e.preventDefault();
    setSaving(true);
    const body = { title: form.title.trim(), text: form.text.trim(), priority: Number(form.priority) };
    try {
      if (form.id) await api.updateNotice(form.id, body);
      else await api.createNotice(body);
      toast(form.id ? "공지를 고쳤습니다." : "공지를 올렸습니다.");
      close();
      load();
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setSaving(false);
    }
  };

  const remove = async (n) => {
    if (!window.confirm(`'${n.title}' 공지를 지울까요? 지운 공지는 되살릴 수 없습니다.`)) return;
    const i = data.items.findIndex((x) => x.id === n.id);
    const near = data.items[i + 1] ?? data.items[i - 1];
    try {
      await api.deleteNotice(n.id);
      // 지운 줄이 없어지므로 옆 줄의 [고치기]로, 남은 줄이 없으면 [+ 새 공지]로 옮긴다
      (near ? document.getElementById(`edit-${near.id}`) : newRef.current)?.focus();
      toast("공지를 지웠습니다.");
      // 이 쪽의 마지막 공지였으면 앞 쪽으로 가야 빈 쪽이 보이지 않는다(setPage가 load를 다시 부른다)
      if (data.items.length === 1 && page > 0) setPage(page - 1);
      else load();
    } catch (err) {
      toast(err.message, "error");
    }
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>공지 관리</h1>
        <span className="sp" />
        <button ref={newRef} className="btn pri sm" onClick={(e) => open(e, EMPTY)}>
          + 새 공지
        </button>
      </div>
      {form && (
        <form className={`sec ${styles.form}`} onSubmit={save}>
          <div className={styles.row} style={{ gridTemplateColumns: "1fr 160px" }}>
            <label className={styles.field}>
              <span>제목</span>
              <input
                className="input"
                required
                maxLength={200}
                value={form.title}
                onChange={(e) => setForm({ ...form, title: e.target.value })}
                autoFocus
              />
            </label>
            <label className={styles.field}>
              <span>중요도</span>
              <select
                className="input"
                value={form.priority}
                onChange={(e) => setForm({ ...form, priority: Number(e.target.value) })}
              >
                {PRIORITIES.map((p) => (
                  <option key={p.value} value={p.value}>
                    {p.value} · {p.label}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <label className={styles.field}>
            <span>내용</span>
            <textarea
              className="input"
              rows={7}
              required
              maxLength={4000}
              value={form.text}
              onChange={(e) => setForm({ ...form, text: e.target.value })}
            />
            <span className="ex">
              **굵은 글씨**처럼 적으면 굵게 보입니다. 사이트에 넣어 둔 그림은 한 줄에 ![설명](/guide/파일이름.png)처럼 적습니다.
            </span>
          </label>
          <div className={styles.buttons}>
            <button type="button" className="btn" onClick={close}>
              취소
            </button>
            <button className="btn pri" disabled={saving}>
              {form.id ? "고친 내용 저장" : "공지 올리기"}
            </button>
          </div>
        </form>
      )}
      {error && <div className="error" role="alert">{error}</div>}
      <div className="sec">
        <table>
          <thead>
            <tr>
              <th style={{ width: 80 }}>중요도</th>
              <th>제목</th>
              <th style={{ width: 150 }}>올린 날</th>
              <th style={{ width: 130 }}>
                <span className="sr-only">고치기·삭제</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data?.items.map((n) => {
              const p = priorityOf(n.priority);
              return (
                <tr key={n.id}>
                  <td>
                    <span className={`pill ${p.pill}`}>{p.label}</span>
                  </td>
                  <td>
                    <b>{n.title}</b>
                    <div className={`ex ${styles.cell}`}>{n.text}</div>
                  </td>
                  <td className="ex">
                    {n.createdAt}
                    {n.updatedAt && n.updatedAt !== n.createdAt && <div>고침 {n.updatedAt}</div>}
                  </td>
                  <td>
                    <div className={styles.buttons}>
                      <button id={`edit-${n.id}`} className="btn sm" onClick={(e) => open(e, { ...n })} aria-label={`고치기, ${n.title}`}>
                        고치기
                      </button>
                      <button className="btn sm danger" onClick={() => remove(n)} aria-label={`삭제, ${n.title}`}>
                        삭제
                      </button>
                    </div>
                  </td>
                </tr>
              );
            })}
            {data && data.items.length === 0 && (
              <tr>
                <td colSpan={4} className={styles.empty}>
                  아직 공지가 없습니다. [+ 새 공지]로 올리세요.
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
      <Pager data={data} page={page} setPage={setPage} />
    </AdminFrame>
  );
}
