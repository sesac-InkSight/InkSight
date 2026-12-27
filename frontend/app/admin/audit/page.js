"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import Pager from "@/components/Pager";
import SuggestInput from "@/components/SuggestInput";
import { useLatest } from "@/lib/useLatest";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";

const ACTIONS = { VIEW: "열람", CREATE: "새로 만듦", WRITE: "수정", DELETE: "삭제", DOWNLOAD: "내려받기" };
const EMPTY = { from: "", to: "", actor: "", examId: "", action: "" };

export default function AdminAuditPage() {
  const [filter, setFilter] = useState(EMPTY); // 입력 중인 조건
  const [query, setQuery] = useState({ ...EMPTY, page: 0 }); // 마지막으로 조회한 조건
  const [data, setData] = useState(null);
  const [error, setError] = useState("");

  // 계정 자동 완성: 처음 글자를 칠 때 계정 목록을 한 번 받아 두고 그 안에서 찾는다.
  // 탈퇴·삭제한 계정은 추천에 없지만 직접 적으면 조회된다
  const accounts = useRef(null);
  const searchAccounts = async (text) => {
    accounts.current ||= Promise.all([api.adminUsers("USER"), api.adminUsers("ADMIN")])
      .then((lists) => lists.flat())
      .catch((e) => {
        accounts.current = null; // 다음에 다시 받는다
        throw e;
      });
    const q = text.toLowerCase();
    return (await accounts.current).filter((u) => u.loginId.toLowerCase().includes(q)).slice(0, 20);
  };

  const next = useLatest();
  const load = useCallback(
    async (q) => {
      const fresh = next();
      try {
        const res = await api.adminAudit(q);
        if (!fresh()) return;
        setData(res);
        setError("");
      } catch (e) {
        if (!fresh()) return;
        setData(null);
        setError(e.message);
      }
    },
    [] // eslint-disable-line react-hooks/exhaustive-deps
  );
  useEffect(() => {
    load(query);
  }, [load, query]);

  const set = (key) => (e) => setFilter({ ...filter, [key]: e.target.value });
  const search = (e) => {
    e.preventDefault();
    setQuery({ ...filter, page: 0 });
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>감사 기록</h1>
      </div>
      <p className="ex">누가 언제 어떤 검사를 열람·수정·삭제했는지 보여 줍니다. 기간을 비우면 최근 7일입니다.</p>

      <form onSubmit={search} style={{ display: "flex", flexWrap: "wrap", gap: 10, alignItems: "end", margin: "12px 0" }}>
        <label>
          시작일 <input className="input" type="date" value={filter.from} max={filter.to} onChange={set("from")} />
        </label>
        <label>
          종료일 <input className="input" type="date" value={filter.to} min={filter.from} onChange={set("to")} />
        </label>
        <div>
          <label htmlFor="audit-actor">계정</label>{" "}
          <SuggestInput
            id="audit-actor"
            className="input"
            wrapStyle={{ display: "inline-block", minWidth: 240 }}
            placeholder="일부만 적어도 됩니다"
            value={filter.actor}
            onChange={(actor) => setFilter((f) => ({ ...f, actor }))}
            search={searchAccounts}
            toText={(u) => u.loginId}
            toNote={(u) => (u.role === "ADMIN" ? "관리자" : "")}
            getKey={(u) => u.id}
          />
        </div>
        <label>
          검사 번호 <input className="input" type="number" min="1" value={filter.examId} onChange={set("examId")} />
        </label>
        <label>
          작업{" "}
          <select className="input" value={filter.action} onChange={set("action")}>
            <option value="">전체</option>
            {Object.entries(ACTIONS).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
        </label>
        <button className="btn pri sm">조회</button>
      </form>

      {error && (
        <div className="error" role="alert">
          {error}
        </div>
      )}
      {data && (
        <>
          <p className="ex">모두 {data.totalItems}건</p>
          <div className="sec" style={{ overflowX: "auto" }}>
            <table>
              <thead>
                <tr>
                  <th>시각</th>
                  <th>계정</th>
                  <th>작업</th>
                  <th>검사 번호</th>
                  <th>결과</th>
                  <th>IP</th>
                  <th>요청</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((e, i) => (
                  <tr key={i}>
                    <td>{e.time.replace("T", " ")}</td>
                    <td>{e.actor === "anonymous" ? "로그인 안 함" : e.actor}</td>
                    <td>{ACTIONS[e.action] || e.action}</td>
                    <td>{e.examId ?? "-"}</td>
                    <td>{e.status < 400 ? "성공" : `실패 (${e.status})`}</td>
                    <td>{e.ip}</td>
                    <td style={{ overflowWrap: "anywhere" }}>
                      <code>
                        {e.method} {e.path}
                      </code>
                    </td>
                  </tr>
                ))}
                {data.items.length === 0 && (
                  <tr>
                    <td colSpan={7} className={styles.empty}>
                      조건에 맞는 기록이 없습니다.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
          <Pager data={data} page={query.page} setPage={(page) => setQuery({ ...query, page })} />
        </>
      )}
    </AdminFrame>
  );
}
