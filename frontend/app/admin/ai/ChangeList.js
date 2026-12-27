"use client";

import { useEffect, useState } from "react";
import Pager from "@/components/Pager";
import { useLatest } from "@/lib/useLatest";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";
import ai from "./ai.module.css";

// 고친 반응 하나하나: 어느 검사의 어느 반응에서, 어느 항목을, 무엇에서 무엇으로 고쳤는지
export default function ChangeList({ filter, fields }) {
  const [field, setField] = useState("");
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [error, setError] = useState("");
  const next = useLatest();

  useEffect(() => {
    const fresh = next();
    api
      .aiChanges({ ...filter, field, page })
      .then((res) => {
        if (!fresh()) return;
        setData(res);
        setError("");
      })
      .catch((e) => {
        if (!fresh()) return;
        setData(null);
        setError(e.message);
      });
  }, [filter, field, page]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <section className={ai.box}>
      <h2>고친 내역{data && ` (${data.totalItems}건)`}</h2>
      <p className={ai.note}>AI 초안을 고쳐서 확정한 반응을 최근 것부터 보여 줍니다.</p>
      <label className={ai.filter}>
        고친 항목
        <select
          className="input"
          style={{ width: 160 }}
          value={field}
          onChange={(e) => {
            setPage(0);
            setField(e.target.value);
          }}
        >
          <option value="">전체</option>
          {fields.map((f) => (
            <option key={f}>{f}</option>
          ))}
          <option>읽기 실패</option>
        </select>
      </label>
      {error && <div className="error" role="alert">{error}</div>}
      {data && data.items.length === 0 && <p className={styles.empty}>고친 기록이 없습니다.</p>}
      {data && data.items.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>확정한 때</th>
              <th>검사 / 반응</th>
              <th>AI 부호 → 확정 부호</th>
              <th>바뀐 항목</th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((c) => (
              <tr key={c.id}>
                <td>
                  {c.createdAt.slice(0, 16).replace("T", " ")}
                  <div className="ex">사용자 {c.userId ?? "-"}</div>
                </td>
                <td>
                  검사 {c.examId}
                  <div className="ex">
                    {c.card} · {c.responseNo}번
                  </div>
                </td>
                <td className={ai.code}>
                  <div>{c.aiCode}</div>
                  <div>→ {c.code}</div>
                </td>
                <td>
                  {c.diffs.length === 0 && <span className="ex">표기만 바뀜</span>}
                  {c.diffs.map((d) => (
                    <div key={d.field}>
                      <b>{d.field}</b>{" "}
                      <span className={ai.code}>
                        {d.ai || "없음"} → {d.fin || "없음"}
                      </span>
                    </div>
                  ))}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <Pager data={data} page={page} setPage={setPage} />
    </section>
  );
}
