"use client";

import { useCallback, useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import Pager from "@/components/Pager";
import { useToast } from "@/components/Toast";
import { api, INQUIRY_STATES } from "@/lib/api";
import styles from "@/components/Board.module.css";

const CATEGORIES = ["버그", "건의", "추가기능", "기타"];

// 문의 관리: 해결 상태로 거르고, 상태를 바꾼다. 최근 문의부터 보인다.
export default function AdminInquiriesPage() {
  const toast = useToast();
  const [state, setState] = useState("");
  const [category, setCategory] = useState("");
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [counts, setCounts] = useState(null);
  const [error, setError] = useState("");

  const load = useCallback(async () => {
    try {
      const [list, c] = await Promise.all([api.adminInquiries({ state, category, page }), api.inquiryCounts()]);
      setData(list);
      setCounts(c);
      setError("");
    } catch (e) {
      setError(e.message);
    }
  }, [state, category, page]);

  useEffect(() => {
    load();
  }, [load]);

  const change = async (item, next) => {
    try {
      await api.changeInquiryState(item.id, next);
      toast(`${item.id}번 문의를 '${INQUIRY_STATES.find((s) => s.key === next).label}'(으)로 바꿨습니다.`);
      load();
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const total = counts ? Object.values(counts).reduce((a, b) => a + b, 0) : 0;
  const pick = (key) => {
    setPage(0);
    setState(key);
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>문의 관리</h1>
        <span className="sp" />
        <select
          className="input"
          style={{ width: 150 }}
          value={category}
          onChange={(e) => {
            setPage(0);
            setCategory(e.target.value);
          }}
        >
          <option value="">전체 종류</option>
          {CATEGORIES.map((c) => (
            <option key={c}>{c}</option>
          ))}
        </select>
      </div>
      <div className={styles.tabs} style={{ marginBottom: 12 }}>
        <button className={`btn sm ${state === "" ? styles.on : ""}`} onClick={() => pick("")}>
          전체 {total}
        </button>
        {INQUIRY_STATES.map((s) => (
          <button key={s.key} className={`btn sm ${state === s.key ? styles.on : ""}`} onClick={() => pick(s.key)}>
            {s.label} {counts?.[s.key] ?? 0}
          </button>
        ))}
      </div>
      {error && <div className="error">{error}</div>}
      <div className="sec">
        <table>
          <thead>
            <tr>
              <th style={{ width: 60 }}>번호</th>
              <th style={{ width: 90 }}>종류</th>
              <th style={{ width: 120 }}>관련 기능</th>
              <th>내용</th>
              <th style={{ width: 170 }}>작성</th>
              <th style={{ width: 120 }}>상태</th>
            </tr>
          </thead>
          <tbody>
            {data?.items.map((i) => {
              const st = INQUIRY_STATES.find((s) => s.key === i.state);
              return (
                <tr key={i.id}>
                  <td>{i.id}</td>
                  <td>{i.category}</td>
                  <td>{i.targetFunc || <span className="ex">-</span>}</td>
                  <td className={styles.cell}>{i.text}</td>
                  <td>
                    {i.writer}
                    <div className="ex">{i.createdAt}</div>
                  </td>
                  <td>
                    <select
                      className={`input pill ${st.pill}`}
                      value={i.state}
                      onChange={(e) => change(i, e.target.value)}
                      aria-label={`${i.id}번 문의 상태`}
                    >
                      {INQUIRY_STATES.map((s) => (
                        <option key={s.key} value={s.key}>
                          {s.label}
                        </option>
                      ))}
                    </select>
                  </td>
                </tr>
              );
            })}
            {data && data.items.length === 0 && (
              <tr>
                <td colSpan={6} className={styles.empty}>
                  해당하는 문의가 없습니다.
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
