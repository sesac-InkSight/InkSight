"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import ExamSearchInput from "@/components/ExamSearchInput";
import NoticeBanner from "@/components/NoticeBanner";
import Pager from "@/components/Pager";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api, STATES, stateIndex } from "@/lib/api";
import styles from "./page.module.css";

const today = () => {
  const d = new Date();
  const pad = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
};

// 진행도: 여섯 단계를 다 늘어놓지 않고, 한 블록에 지금 단계와 막대만 보인다.
function Progress({ state }) {
  const now = stateIndex(state);
  const done = state === "COMPLETE";
  const total = STATES.length;
  const tip = STATES.map((s, i) => `${i < now || done ? "✓" : i === now ? "▶" : "·"} ${s.label}`).join("\n");
  return (
    <div className={`${styles.prog} ${done ? styles.progDone : ""}`} title={tip}>
      <div className={styles.progHead}>
        <span className={styles.progLabel}>{done ? "✓ 작성 완료" : STATES[now]?.label}</span>
        <span className={styles.progCount}>
          {now + 1}/{total}단계
        </span>
      </div>
      <div className={styles.bar} aria-hidden="true">
        {STATES.map((s, i) => (
          <span key={s.key} className={i < now || done ? styles.segDone : i === now ? styles.segNow : styles.seg} />
        ))}
      </div>
    </div>
  );
}

function action(item) {
  switch (item.state) {
    case "WRITING":
      return { label: "이어서 기록", href: `/exams/${item.id}/record` };
    case "EXAMINATION":
      return { label: "결과지 분석", href: `/exams/${item.id}/analysis`, primary: true };
    case "COMPLETE":
      return { label: "결과지 보기", href: `/exams/${item.id}/analysis` };
    default:
      return { label: "이어서 검토", href: `/exams/${item.id}/analysis` };
  }
}

export default function ClientListPage() {
  const router = useRouter();
  const toast = useToast();
  const [q, setQ] = useState("");
  const [query, setQuery] = useState("");
  const [state, setState] = useState("");
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [error, setError] = useState("");
  const [form, setForm] = useState(null);
  const [saving, setSaving] = useState(false);
  const [codeError, setCodeError] = useState(""); // 내담자 코드가 이미 있을 때 칸 아래에 보여 줄 경고

  const next = useLatest();
  const load = useCallback(async () => {
    const fresh = next();
    try {
      const res = await api.listExams({ q: query, state, page });
      if (!fresh()) return;
      setData(res);
      setError("");
    } catch (e) {
      if (fresh()) setError(e.message);
    }
  }, [query, state, page]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    load();
  }, [load]);

  const create = async (e) => {
    e.preventDefault();
    setCodeError("");
    setSaving(true);
    try {
      const doc = await api.createExam({
        clientCode: form.clientCode.trim(),
        clientName: form.clientName.trim() || null,
        examDate: form.examDate,
      });
      router.push(`/exams/${doc.id}/record`);
    } catch (err) {
      if (err.code === "DUPLICATE_CLIENT_CODE") setCodeError(err.message);
      toast(err.message, "error");
      setSaving(false);
    }
  };

  // 이름 고치기: 칸을 벗어나거나 Enter를 누르는 즉시 저장한다. Esc는 취소.
  const [editing, setEditing] = useState(null); // { id, value }
  const cancelled = useRef(false);
  const newExamRef = useRef(null); // 새 검사 칸을 닫으면 여기로 포커스를 돌려놓는다
  const saveName = async (item) => {
    const value = editing.value.trim();
    setEditing(null);
    if (cancelled.current) {
      cancelled.current = false;
      return;
    }
    if (value === (item.clientName || "")) return;
    try {
      const res = await api.renameClient(item.id, value);
      setData((d) => ({ ...d, items: d.items.map((it) => (it.id === item.id ? { ...it, clientName: res.clientName } : it)) }));
      toast("이름을 고쳤습니다.");
    } catch (err) {
      toast(err.message, "error");
    }
  };

  // 받다가 실패하면(로그인 풀림, 지워진 검사 등) 오류 화면으로 가지 않고 서버가 준 사유를 알림으로 보여 준다
  const downloadWord = async (item, hwpx = false) => {
    try {
      await (hwpx ? api.downloadHwpx(item.id) : api.downloadDocx(item.id));
    } catch (err) {
      toast(err.message, "error");
    }
  };

  const remove = async (item) => {
    if (!window.confirm(`${item.clientCode} (${item.examDate}) 검사 기록을 지울까요? 휴지통에서 30일 안에 되살릴 수 있습니다.`)) return;
    const i = data.items.findIndex((it) => it.id === item.id);
    const near = data.items[i + 1] ?? data.items[i - 1];
    try {
      await api.deleteExam(item.id);
      // 지운 줄이 없어지므로 옆 줄로 옮긴다. Enter가 이어져도 지워지지 않게 [삭제]가 아닌 작업 링크로 간다
      (near ? document.getElementById(`open-${near.id}`) : newExamRef.current)?.focus();
      toast("검사 기록을 휴지통으로 옮겼습니다.");
      load();
    } catch (err) {
      toast(err.message, "error");
    }
  };

  return (
    <>
      <TopBar showListLink={false} />
      <NoticeBanner />
      <main id="main" className="wrap">
        <h1 className="sr-only">내담자 리스트</h1>
        <div className={styles.filters}>
          <form
            className={styles.search}
            onSubmit={(e) => {
              e.preventDefault();
              setPage(0);
              setQuery(q.trim());
            }}
          >
            <ExamSearchInput
              className="input"
              aria-label="내담자 코드 또는 이름"
              placeholder="내담자 코드 또는 이름"
              value={q}
              onChange={setQ}
              onPick={(text) => {
                setPage(0);
                setQuery(text);
              }}
            />
            <button className="btn">검색</button>
          </form>
          <select
            className={`input ${styles.select}`}
            aria-label="검사 상태로 거르기"
            value={state}
            onChange={(e) => {
              setPage(0);
              setState(e.target.value);
            }}
          >
            <option value="">전체 단계</option>
            {STATES.map((s) => (
              <option key={s.key} value={s.key}>
                {s.label}
              </option>
            ))}
          </select>
          <button
            ref={newExamRef}
            className={`btn pri ${styles.newExam}`}
            disabled={!!form}
            onClick={() => setForm({ clientCode: "", clientName: "", examDate: today() })}
          >
            + 새 검사
          </button>
          <Link href="/trash" className="btn">
            휴지통
          </Link>
        </div>

        {form && (
          <form className={`sec ${styles.newForm} ${codeError ? styles.withError : ""}`} onSubmit={create}>
            <h2 className={styles.formTitle}>새 검사 시작</h2>
            <label className={styles.field}>
              <span>내담자 코드</span>
              <input
                className={`input ${codeError ? styles.invalid : ""}`}
                required
                maxLength={45}
                placeholder="예: C-0010"
                value={form.clientCode}
                onChange={(e) => {
                  setCodeError("");
                  setForm({ ...form, clientCode: e.target.value });
                }}
                aria-invalid={!!codeError}
                autoFocus
              />
              {codeError && (
                <span className={styles.fieldError} role="alert">
                  {codeError}
                </span>
              )}
            </label>
            <label className={styles.field}>
              <span>내담자 이름 (선택)</span>
              <input
                className="input"
                maxLength={45}
                value={form.clientName}
                onChange={(e) => setForm({ ...form, clientName: e.target.value })}
              />
            </label>
            <label className={styles.field}>
              <span>검사일</span>
              <input
                className="input"
                type="date"
                required
                value={form.examDate}
                onChange={(e) => setForm({ ...form, examDate: e.target.value })}
              />
            </label>
            <div className={styles.formButtons}>
              <button type="button" className="btn" onClick={() => {
                  flushSync(() => {
                    setForm(null);
                    setCodeError("");
                  });
                  newExamRef.current.focus(); // 칸이 닫혀 버튼이 다시 눌리게 된 뒤에 옮긴다
                }}>
                취소
              </button>
              <button type="submit" className="btn pri" disabled={saving}>
                검사 기록 시작
              </button>
            </div>
          </form>
        )}

        {error && <div className="error" role="alert">{error}</div>}

        <div className="sec">
          <table>
            <thead>
              <tr>
                <th style={{ width: 120 }}>내담자 코드</th>
                <th style={{ width: 160 }}>이름</th>
                <th style={{ width: 110 }}>검사일</th>
                <th style={{ width: 130 }}>작업</th>
                <th style={{ textAlign: "right" }}>진행도</th>
                <th style={{ width: 60 }}>
                  <span className="sr-only">삭제</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {data?.items.map((item) => {
                const act = action(item);
                return (
                  <tr key={item.id}>
                    <td>{item.clientCode}</td>
                    <td>
                      {editing?.id === item.id ? (
                        <input
                          className="input"
                          autoFocus
                          maxLength={45}
                          aria-label="내담자 이름"
                          value={editing.value}
                          onChange={(e) => setEditing({ id: item.id, value: e.target.value })}
                          onBlur={() => saveName(item)}
                          onKeyDown={(e) => {
                            // 한글 조합 중 Enter는 글자를 확정하는 키라서 저장으로 보지 않는다
                            if ((e.key !== "Enter" && e.key !== "Escape") || e.nativeEvent.isComposing) return;
                            e.preventDefault(); // 막지 않으면 같은 Enter가 포커스를 받은 [수정]을 눌러 칸이 다시 열린다
                            if (e.key === "Escape") cancelled.current = true;
                            const input = e.currentTarget;
                            flushSync(() => input.blur()); // blur가 저장(또는 취소)하고 칸을 닫는다
                            document.getElementById(`name-edit-${item.id}`)?.focus();
                          }}
                        />
                      ) : (
                        <>
                          {item.clientName || <span className="ex">-</span>}{" "}
                          <button
                            id={`name-edit-${item.id}`}
                            className={styles.nameEdit}
                            title="이름 고치기"
                            aria-label={`수정, ${item.clientCode} 이름`}
                            onClick={() => setEditing({ id: item.id, value: item.clientName || "" })}
                          >
                            수정
                          </button>
                        </>
                      )}
                    </td>
                    <td>{item.examDate}</td>
                    <td>
                      <Link id={`open-${item.id}`} href={act.href} className={`btn sm ${act.primary ? "pri" : ""}`} aria-label={`${act.label}, ${item.clientCode}`}>
                        {act.label}
                      </Link>
                    </td>
                    <td>
                      <div className={styles.rt}>
                        <button
                          type="button"
                          onClick={() => downloadWord(item)}
                          aria-label={`Word (.docx), ${item.clientCode}`}
                          className="btn sm"
                          title={
                            item.state === "COMPLETE"
                              ? "작성 완료된 결과지를 Word로 내려받습니다."
                              : "지금까지 작성한 내용을 Word로 내려받습니다. 아직 없는 부분은 비어 있습니다."
                          }
                        >
                          ⤓ Word (.docx)
                        </button>
                        <button
                          type="button"
                          onClick={() => downloadWord(item, true)}
                          aria-label={`한글 (.hwpx), ${item.clientCode}`}
                          className="btn sm"
                          title="지금까지 작성한 내용을 한글(.hwpx)로 내려받습니다."
                        >
                          ⤓ 한글 (.hwpx)
                        </button>
                        <Progress state={item.state} />
                      </div>
                    </td>
                    <td>
                      <button className="btn sm danger" onClick={() => remove(item)} title="검사 기록 지우기" aria-label={`삭제, ${item.clientCode}`}>
                        삭제
                      </button>
                    </td>
                  </tr>
                );
              })}
              {data && data.items.length === 0 && (
                <tr>
                  <td colSpan={6} className={styles.empty}>
                    {query || state ? "찾는 검사 기록이 없습니다." : "아직 검사 기록이 없습니다. [+ 새 검사]로 시작하세요."}
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        <Pager data={data} page={page} setPage={setPage} />

        <p className="ex">
          &apos;검사 완료&apos; 상태인 내담자부터 [결과지 분석]을 시작할 수 있습니다. Word(.docx)는 어느 단계에서든
          지금까지 작성한 내용으로 내려받을 수 있습니다.
        </p>
      </main>
    </>
  );
}
