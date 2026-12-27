"use client";

import { useCallback, useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import ModalShell from "@/components/ModalShell";
import Pager from "@/components/Pager";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api, INQUIRY_STATES } from "@/lib/api";
import styles from "@/components/Board.module.css";

const CATEGORIES = ["버그", "건의", "추가기능", "기타"];

// 문의 관리: 해결 상태로 거르고, 상태를 바꾸거나 지운다. 최근 문의부터 보인다.
export default function AdminInquiriesPage() {
  const toast = useToast();
  const [state, setState] = useState("");
  const [category, setCategory] = useState("");
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [counts, setCounts] = useState(null);
  const [error, setError] = useState("");
  const [detail, setDetail] = useState(null);

  const next = useLatest();
  const load = useCallback(async () => {
    const fresh = next();
    try {
      const [list, c] = await Promise.all([api.adminInquiries({ state, category, page }), api.inquiryCounts()]);
      if (!fresh()) return;
      setData(list);
      setCounts(c);
      setError("");
    } catch (e) {
      if (fresh()) setError(e.message);
    }
  }, [state, category, page]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    load();
  }, [load]);

  const change = async (item, next) => {
    try {
      await api.changeInquiryState(item.id, next);
      toast(`${item.id}번 문의를 '${INQUIRY_STATES.find((s) => s.key === next).label}'(으)로 바꿨습니다.`);
      if (detail?.id === item.id) setDetail({ ...detail, state: next });
      load();
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const remove = async (item) => {
    if (!window.confirm(`${item.id}번 문의를 지울까요? 첨부 이미지도 함께 지워지며 되살릴 수 없습니다.`)) return;
    try {
      await api.deleteInquiry(item.id);
      toast(`${item.id}번 문의를 지웠습니다.`);
      setDetail(null);
      // 쪽의 마지막 문의를 지우면 빈 쪽이 남지 않게 앞 쪽으로 간다
      if (data.items.length === 1 && page > 0) setPage(page - 1);
      else load();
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
          aria-label="문의 종류로 거르기"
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
        <button className={`btn sm ${state === "" ? styles.on : ""}`} onClick={() => pick("")} aria-pressed={state === ""}>
          전체 {total}
        </button>
        {INQUIRY_STATES.map((s) => (
          <button key={s.key} className={`btn sm ${state === s.key ? styles.on : ""}`} onClick={() => pick(s.key)} aria-pressed={state === s.key}>
            {s.label} {counts?.[s.key] ?? 0}
          </button>
        ))}
      </div>
      {error && <div className="error" role="alert">{error}</div>}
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
                  <td>
                    <button className={styles.preview} onClick={() => setDetail(i)} title="눌러서 문의 전체 보기">
                      {i.text}
                    </button>
                    {i.imageIds?.length > 0 && <div className="ex">이미지 {i.imageIds.length}장</div>}
                  </td>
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
      {detail && <InquiryDetail item={detail} onClose={() => setDetail(null)} onChange={change} onDelete={remove} />}
    </AdminFrame>
  );
}

// 문의 상세보기. 긴 글도 끝까지 읽을 수 있게 따로 띄운다. Esc(ModalShell)나 바깥을 누르면 닫힌다.
function InquiryDetail({ item, onClose, onChange, onDelete }) {
  const st = INQUIRY_STATES.find((s) => s.key === item.state);
  return (
    <ModalShell label={`${item.id}번 문의`} onClose={onClose} onClick={onClose}>
      <div className={styles.dialog} onClick={(e) => e.stopPropagation()}>
        <div className={styles.dialogHead}>
          <h2>{item.id}번 문의</h2>
          <span className="sp" />
          <button className="btn sm danger" onClick={() => onDelete(item)}>
            삭제
          </button>
          <button className="btn sm" onClick={onClose} aria-label="닫기">
            닫기
          </button>
        </div>
        <dl className={styles.meta}>
          <dt>종류</dt>
          <dd>{item.category}</dd>
          <dt>관련 기능</dt>
          <dd>{item.targetFunc || "-"}</dd>
          <dt>작성</dt>
          <dd>{item.writer}</dd>
          <dt>작성일</dt>
          <dd>{item.createdAt}</dd>
          <dt>상태</dt>
          <dd>
            <select
              className={`input pill ${st.pill}`}
              value={item.state}
              onChange={(e) => onChange(item, e.target.value)}
              aria-label={`${item.id}번 문의 상태`}
            >
              {INQUIRY_STATES.map((s) => (
                <option key={s.key} value={s.key}>
                  {s.label}
                </option>
              ))}
            </select>
          </dd>
        </dl>
        <div className={styles.fullText}>
          {item.text}
          {item.imageIds?.map((id, n) => (
            // 누르면 새 탭에서 원래 크기로 본다
            <a key={id} href={api.inquiryImageUrl(id)} target="_blank" rel="noreferrer">
              {/* eslint-disable-next-line @next/next/no-img-element -- 관리자 세션 쿠키로 받는 이미지라 next/image를 거칠 수 없다 */}
              <img src={api.inquiryImageUrl(id)} alt={`첨부 이미지 ${n + 1}`} style={{ display: "block", maxWidth: "100%", marginTop: 8 }} />
            </a>
          ))}
        </div>
      </div>
    </ModalShell>
  );
}
