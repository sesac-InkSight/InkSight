"use client";

import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import CardCanvas from "@/components/CardCanvas";
import ExamSteps from "@/components/ExamSteps";
import ModalShell, { modalOpen } from "@/components/ModalShell";
import OcrUnavailableModal from "@/components/OcrUnavailableModal";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api, CARDS, cardImage } from "@/lib/api";
import styles from "./record.module.css";

const newId = () =>
  typeof crypto !== "undefined" && crypto.randomUUID ? crypto.randomUUID() : `r-${Date.now()}-${Math.random()}`;

const isBlank = (r) => !r.response?.trim() && !r.inquiry?.trim() && !r.wholeW && r.marks.length === 0;

// 카드 순서대로, 같은 카드 안에서는 적은 순서대로 정렬한다.
// 반응 번호는 무엇이든 적은 반응에만 붙인다(미리 만들어 둔 빈 칸은 번호 없음).
const ordered = (list) => {
  let n = 0;
  return list
    .map((r, i) => ({ r, i }))
    .sort((a, b) => CARDS.indexOf(a.r.card) - CARDS.indexOf(b.r.card) || a.i - b.i)
    .map(({ r }) => ({ ...r, no: isBlank(r) ? null : ++n }));
};

const blankFor = (card) => ({ id: newId(), card, response: "", inquiry: "", wholeW: false, rotation: null, marks: [] });
// 카드 방향. 값 null = 바로 봄. 형태질 표 항목이 방향에 따라 달라 AI 부호 제안에 쓴다
const ROTATIONS = [
  { value: null, label: "∧", title: "바로 봄" },
  { value: "<", label: "<", title: "왼쪽으로 돌림" },
  { value: "v", label: "∨", title: "거꾸로" },
  { value: ">", label: ">", title: "오른쪽으로 돌림" },
];

// 반응이 하나도 없는 카드에 빈 반응 칸을 하나씩 미리 만들어 둔다
const withBlankCards = (list) => {
  const has = new Set(list.map((r) => r.card));
  return [...list, ...CARDS.filter((c) => !has.has(c)).map(blankFor)];
};

const SAVE_LABEL = {
  saved: { text: "✓ 자동 저장됨", cls: "p-ok" },
  dirty: { text: "저장 대기", cls: "p-gray" },
  saving: { text: "저장 중…", cls: "p-gray" },
  error: { text: "저장 실패 · 다시 시도 중", cls: "p-red" },
  halted: { text: "저장 중단 · 저장할 수 없음", cls: "p-red" },
  conflict: { text: "저장 중단 · 다른 탭에서 바뀜", cls: "p-red" },
};

const AUTOSAVE_MS = 5000;

// 다시 보내면 성공할 수 있는 오류: 연결 끊김, 로그인 풀림(다시 로그인하면 이어진다), 너무 잦은 요청, 서버 오류.
// 그 밖의 4xx(분석이 시작된 검사, 지워진 검사, 권한 없음 등)는 몇 번을 보내도 같은 답이라 재시도하지 않는다.
const retryable = (e) => e.status === 0 || e.status === 401 || e.status === 429 || e.status >= 500;

export default function RecordPage() {
  const { id } = useParams();
  const router = useRouter();
  const [ocrBlocked, setOcrBlocked] = useState(null); // 사진 읽기를 쓸 수 없을 때 그 이유
  const [checkingOcr, setCheckingOcr] = useState(false);

  // 이 서버에서 사진 읽기(AI)를 쓸 수 있을 때만 다음 화면으로 넘어간다
  const openOcr = async () => {
    setCheckingOcr(true);
    try {
      const s = await api.getOcrStatus();
      if (s.available) router.push(`/exams/${id}/ocr`);
      else setOcrBlocked(s.reason || "UNKNOWN");
    } catch {
      setOcrBlocked("UNKNOWN");
    } finally {
      setCheckingOcr(false);
    }
  };
  const toast = useToast();
  const [doc, setDoc] = useState(null);
  const [responses, setResponses] = useState([]);
  const [card, setCard] = useState("I");
  const [save, setSave] = useState("saved");
  const [error, setError] = useState("");
  const [fresh, setFresh] = useState(null);
  const [askWords, setAskWords] = useState(false); // 저장 안내 다음에 뜨는 '대체할 단어 입력' 창
  const [words, setWords] = useState([{ from: "", to: "" }]);
  const [sendingWords, setSendingWords] = useState(false);
  const [savedTo, setSavedTo] = useState(null); // Word 저장 안내 창이 열려 있으면 확인 뒤에 갈 주소
  const latest = useRef(responses);
  const timer = useRef(null);
  const saving = useRef(Promise.resolve());
  const version = useRef(0); // 마지막으로 받은 기록 번호. 저장할 때 보내 두 탭의 덮어쓰기를 막는다
  const conflict = useRef(false); // 다른 탭이 먼저 저장해 이 화면의 저장을 멈춘 상태
  const [conflicted, setConflicted] = useState(false);
  const halted = useRef(false); // 다시 보내도 소용없는 오류로 저장을 멈춘 상태
  const [haltedMsg, setHaltedMsg] = useState("");
  const mounted = useRef(true);
  const [loggedOut, setLoggedOut] = useState(false); // 저장하다 로그인이 풀렸음을 알게 된 상태. 다시 로그인하면 저장이 이어진다
  const failedNotified = useRef(false); // 자동 저장이 연달아 실패하는 동안 알림은 처음 한 번만 띄운다(그다음은 상태 알약이 알려 준다)
  // 서버에서 받은 검사로 화면을 채운다. 고칠 수 있는 단계면 반응이 없는 카드에 빈 칸을 만든다.
  const applyDoc = useCallback((d, keepCard) => {
    setDoc(d);
    version.current = d.recordVersion ?? 0;
    const saved = d.responses || [];
    const canEdit = d.state === "WRITING" || d.state === "EXAMINATION";
    const list = ordered(canEdit ? withBlankCards(saved) : saved);
    setResponses(list);
    latest.current = list;
    const last = saved.length ? ordered(saved)[saved.length - 1] : null;
    if (last && !keepCard) setCard(last.card);
  }, []);

  useEffect(() => {
    api
      .getRecord(id)
      .then((d) => applyDoc(d, false))
      .catch((e) => setError(e.message));
  }, [id, applyDoc]);

  // 결과지 분석을 시작한 뒤 기록을 고치려면 경고하고, 동의하면 분석 결과를 지우고 다시 고칠 수 있게 연다
  const reopen = async () => {
    const msg =
      "이미 AI 분석이 된 검사입니다.\n\n검사 기록을 고치면 AI 부호 제안, 확정한 부호, 구조적 요약, 보고서가 모두 지워집니다. " +
      "기록을 고친 뒤 [결과지 분석]에서 AI 분석을 다시 해야 합니다.\n\n계속할까요?";
    if (!window.confirm(msg)) return;
    try {
      applyDoc(await api.reopenRecord(id), true);
      toast("검사 기록을 고칠 수 있게 열었습니다. 이전 분석 결과는 지웠습니다.");
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const editable = doc && (doc.state === "WRITING" || doc.state === "EXAMINATION");

  // 다른 탭이 먼저 저장했다는 답을 받았을 때: 저장을 멈추고 어느 쪽을 쓸지 묻는다
  const stopOnConflict = useCallback(() => {
    conflict.current = true;
    setConflicted(true);
    clearTimeout(timer.current);
    timer.current = null;
    setSave("conflict");
  }, []);

  // 서버가 같은 답만 줄 오류를 받았을 때: 저장을 멈추고 이유를 알린다
  const halt = useCallback((message) => {
    halted.current = true;
    setHaltedMsg(message);
    clearTimeout(timer.current);
    timer.current = null;
    setSave("halted");
  }, []);

  const flush = useCallback(() => {
    clearTimeout(timer.current);
    timer.current = null;
    saving.current = saving.current.then(async () => {
      if (conflict.current || halted.current) return false; // 어느 쪽을 쓸지 정하기 전이나 멈춘 뒤에는 보내지 않는다
      setSave("saving");
      try {
        // 빈 칸은 저장하지 않는다. 번호는 서버가 다시 붙인다.
        const res = await api.autoSave(id, latest.current.filter((r) => !isBlank(r)), version.current);
        version.current = res.recordVersion ?? version.current;
        failedNotified.current = false;
        setLoggedOut(false);
        setSave("saved");
        return true;
      } catch (e) {
        if (e.code === "RECORD_CONFLICT") {
          stopOnConflict();
          return false;
        }
        if (!retryable(e)) {
          halt(e.message);
          return false;
        }
        setSave("error");
        setLoggedOut(e.status === 401);
        if (e.status === 401) {
          // 안내 띠가 알려 주므로 알림은 띄우지 않는다. 글은 화면에 남고 4초마다 다시 보낸다
          failedNotified.current = true;
        } else if (!failedNotified.current) {
          failedNotified.current = true;
          toast(`${e.message} 4초마다 다시 시도합니다.`, "error");
        }
        if (mounted.current) timer.current = setTimeout(flush, 4000); // 화면을 떠난 뒤에는 다시 보내지 않는다
        return false;
      }
    });
    return saving.current;
  }, [id, toast, stopOnConflict, halt]);

  const update = (next) => {
    const list = ordered(next);
    latest.current = list;
    setResponses(list);
    if (conflict.current || halted.current) return; // 저장이 멈춘 동안은 화면에서만 고치고, 어느 쪽을 쓸지 정한 뒤에 보낸다
    setSave("dirty");
    // 5초마다 한 번, 그때까지 바뀐 반응 전체를 보내 서버의 기록을 덮어쓴다(계속 쓰는 중에도 미뤄지지 않는다)
    if (!timer.current) timer.current = setTimeout(flush, AUTOSAVE_MS);
  };

  // 화면 안에서 다른 곳으로 옮길 때: 보내기를 기다리던 내용은 한 번 보내 두고, 그 뒤 재시도 타이머는 남기지 않는다
  const flushRef = useRef(flush);
  flushRef.current = flush;
  useEffect(() => {
    mounted.current = true; // 개발 모드(StrictMode)는 효과를 한 번 지웠다 다시 켠다
    return () => {
      mounted.current = false;
      if (timer.current) flushRef.current();
      clearTimeout(timer.current);
      timer.current = null;
    };
  }, []);

  // 화면을 떠날 때 저장하지 않은 내용이 있으면 알려 준다
  useEffect(() => {
    const warn = (e) => {
      if (save !== "saved") {
        e.preventDefault();
        e.returnValue = "";
      }
    };
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [save]);

  const cardResponses = useMemo(() => responses.filter((r) => r.card === card), [responses, card]);
  // 이 카드의 마지막 반응이 비어 있으면 빈 반응을 또 만들지 못하게 한다
  const lastBlank = cardResponses.length > 0 && isBlank(cardResponses[cardResponses.length - 1]);
  const filledCount = useMemo(() => responses.filter((r) => !isBlank(r)).length, [responses]);
  const cardsWithResponses = useMemo(
    () => new Set(responses.filter((r) => !isBlank(r)).map((r) => r.card)),
    [responses],
  );

  const change = (rid, patch) => update(responses.map((r) => (r.id === rid ? { ...r, ...patch } : r)));

  const addResponse = () => {
    const blank = blankFor(card);
    update([...responses, blank]);
    setFresh(blank.id);
  };

  const removeResponse = (r) => {
    if (!isBlank(r) && !window.confirm(`반응 ${r.no}을(를) 지울까요?`)) return;
    update(responses.filter((x) => x.id !== r.id));
  };

  const draw = (r, shape) => {
    // 같은 카드 안에서 표시한 순서. 부호화 때 조직화 판단에 쓴다.
    // [전체(W)]를 켠 채로 그리면 W는 그대로 두고 부분 표시(예: 눈·입을 짚은 곳)로 남긴다. 흰 공간(S) 판단과 검토에 쓴다
    const order = Math.max(0, ...cardResponses.flatMap((x) => x.marks.map((m) => m.order || 0))) + 1;
    change(r.id, { marks: [...r.marks, { order, ...shape }] });
  };

  // 그린 표시가 있으면 마지막 표시부터 지우고, 표시가 없을 때 W를 끈다
  const removeLastMark = (r) => {
    if (r.marks.length > 0) {
      change(r.id, { marks: r.marks.slice(0, -1) });
      return;
    }
    if (r.wholeW) {
      change(r.id, { wholeW: false });
    }
  };

  // 앞(-1) 또는 뒤(+1) 카드로 옮긴다
  const move = useCallback(
    (step) => {
      const i = CARDS.indexOf(card) + step;
      if (i >= 0 && i < CARDS.length) {
        setCard(CARDS[i]);
        window.scrollTo({ top: 0 });
      }
    },
    [card],
  );

  // 글을 적는 중이 아닐 때 키보드 ←, →로도 카드를 옮긴다
  useEffect(() => {
    const onKey = (e) => {
      if (modalOpen()) return; // 창이 떠 있는 동안에는 방향키로 카드를 넘기지 않는다
      const tag = e.target?.tagName;
      if (tag === "TEXTAREA" || tag === "INPUT" || tag === "SELECT" || e.target?.isContentEditable) return;
      if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
      if (e.key === "ArrowLeft") move(-1);
      if (e.key === "ArrowRight") move(1);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [move]);

  // 반응 전체를 한 번에 보낸다(저장 + JSON 기록 + 기록 중이면 검사 완료). 보내지 못하면 false
  const submit = async () => {
    clearTimeout(timer.current);
    timer.current = null;
    await saving.current; // 이미 나간 자동 저장이 끝난 뒤에 보낸다
    if (conflict.current) {
      toast("다른 탭에서 기록이 바뀌었습니다. 위 안내에서 어느 쪽을 쓸지 먼저 골라 주세요.", "error");
      return false;
    }
    setSave("saving");
    try {
      const d = await api.submitRecord(id, latest.current.filter((r) => !isBlank(r)), version.current);
      setDoc(d);
      version.current = d.recordVersion ?? version.current;
      failedNotified.current = false;
      setSave("saved");
      return true;
    } catch (e) {
      if (e.code === "RECORD_CONFLICT") {
        stopOnConflict();
        return false;
      }
      setSave("error");
      toast(e.message, "error");
      return false;
    }
  };

  // 충돌 해결 ①: 다른 탭에서 저장한 최신 기록을 불러온다(이 화면에서 고친 내용은 버린다)
  const loadLatest = async () => {
    try {
      const d = await api.getRecord(id);
      conflict.current = false;
      setConflicted(false);
      halted.current = false;
      setHaltedMsg("");
      applyDoc(d, true);
      setSave("saved");
      toast("최신 기록을 불러왔습니다.");
    } catch (e) {
      toast(e.message, "error");
    }
  };

  // 충돌 해결 ②: 이 화면의 내용으로 덮어쓴다(다른 탭에서 저장한 내용은 사라진다)
  const keepMine = async () => {
    if (!window.confirm("다른 탭에서 저장한 내용이 사라지고, 이 화면의 내용으로 바뀝니다. 계속할까요?")) return;
    try {
      const d = await api.getRecord(id);
      version.current = d.recordVersion ?? 0;
      conflict.current = false;
      setConflicted(false);
      setSave("dirty");
      flush();
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const complete = async () => {
    const filled = responses.filter((r) => !isBlank(r));
    if (filled.length === 0) {
      toast("적은 반응이 없습니다. 반응을 하나 이상 적어 주세요.", "error");
      return;
    }
    const noText = filled.filter((r) => !r.response?.trim());
    if (noText.length > 0) {
      toast(`반응 칸이 비어 있는 반응이 있습니다: ${noText.map((r) => r.no).join(", ")}번`, "error");
      return;
    }
    const msg =
      `반응 ${filled.length}개로 검사를 완료할까요? 완료하면 기록이 Word 파일로 저장됩니다. 완료 후에도 결과지 분석 전까지는 기록을 고칠 수 있습니다.`;
    if (!window.confirm(msg)) return;
    latest.current = ordered(filled);
    setResponses(latest.current);
    // 5초 자동 저장은 멈추고, 반응 전체를 한 번에 보내 저장과 검사 완료를 함께 처리한다
    if (!(await submit())) return;
    // 검사를 마치면 지금까지 기록한 반응을 Word로 자동 저장한다
    try {
      await api.downloadDocx(id);
      setSavedTo("/"); // 안내 창에서 확인을 누르면 내담자 리스트로 간다
      return;
    } catch (e) {
      toast(`검사는 완료했지만 Word 파일을 저장하지 못했습니다. 내담자 리스트에서 다시 내려받아 주세요. (${e.message})`, "error");
    }
    router.push("/");
  };

  // 다음 단계로 넘어가기 직전에 기록을 Word로 저장한다. 저장에 실패해도 화면은 옮긴다.
  // 읽기 전용(결과지 분석이 시작된 뒤)이면 기록이 바뀔 수 없으니 저장·다운로드 없이 그냥 옮긴다.
  const leaving = useRef(false);
  const saveWordThenGo = async (e, href) => {
    if (!editable) return; // 링크가 그대로 화면을 옮긴다
    if (e.metaKey || e.ctrlKey || e.shiftKey || e.button) return; // 새 탭으로 여는 클릭은 그대로 둔다
    e.preventDefault();
    if (leaving.current) return;
    leaving.current = true;
    if (!(await submit())) {
      leaving.current = false;
      return;
    }
    try {
      await api.downloadDocx(id);
      setSavedTo(href); // 안내 창에서 확인을 누르면 그때 화면을 옮긴다
      return;
    } catch (err) {
      toast(`Word 파일을 저장하지 못했습니다. 내담자 리스트에서 내려받아 주세요. (${err.message})`, "error");
    }
    router.push(href);
  };

  // Esc: 다음 화면으로 가려던 것을 취소하고 이 화면에 머문다(검사지 파일은 이미 내려받았다)
  const cancelMove = () => {
    setSavedTo(null);
    setAskWords(false);
    leaving.current = false;
  };

  // 입력한 대체 단어를 서버로 보낸 뒤 화면을 옮긴다. 보내지 못하면 입력을 남겨 두고 창에 머문다
  const sendWords = async () => {
    const list = words.map((w) => ({ from: w.from.trim(), to: w.to.trim() })).filter((w) => w.from);
    if (list.length > 0) {
      setSendingWords(true);
      try {
        await api.saveReplaceWords(id, list);
      } catch (err) {
        toast(err.message, "error");
        setSendingWords(false);
        return;
      }
      setSendingWords(false);
    }
    router.push(savedTo);
  };

  if (error) {
    return (
      <>
        <TopBar />
        <main className="wrap">
          <div className="error" role="alert">{error}</div>
        </main>
      </>
    );
  }
  if (!doc) return <TopBar />;

  const status = SAVE_LABEL[save];
  const cardIndex = CARDS.indexOf(card);

  return (
    <>
      <TopBar client={doc.clientCode}>{editable && <span className={`pill ${status.cls}`}>{status.text}</span>}</TopBar>
      {savedTo && !askWords && (
        <ModalShell className={styles.backdrop} label="검사지 파일 저장 안내" onClose={cancelMove}>
          <div className={styles.modal}>
            <p>검사지 원본 파일이 다운로드되었습니다. 확인하신 다음, 검사지에서 대체할 단어를 입력해주세요.</p>
            <button className="btn pri" autoFocus onClick={() => setAskWords(true)}>
              확인
            </button>
          </div>
        </ModalShell>
      )}
      {savedTo && askWords && (
        <ModalShell className={styles.backdrop} label="대체할 단어 입력" onClose={sendingWords ? undefined : cancelMove}>
          <div className={styles.modal}>
            <h2>대체할 단어 입력</h2>
            <ul className={styles.words}>
              {words.map((w, i) => (
                <li key={i}>
                  <input
                    className="input"
                    value={w.from}
                    onChange={(e) => setWords(words.map((x, j) => (j === i ? { ...x, from: e.target.value } : x)))}
                  />
                  <span>을(를)</span>
                  <input
                    className="input"
                    value={w.to}
                    onChange={(e) => setWords(words.map((x, j) => (j === i ? { ...x, to: e.target.value } : x)))}
                  />
                  <span>(으)로 바꿔주세요.</span>
                  <button
                    className="btn sm"
                    aria-label="이 줄 지우기"
                    disabled={words.length === 1}
                    onClick={() => setWords(words.filter((_, j) => j !== i))}
                  >
                    ✕
                  </button>
                </li>
              ))}
            </ul>
            <button className="btn sm" onClick={() => setWords([...words, { from: "", to: "" }])}>
              + 추가
            </button>
            <button className="btn pri" disabled={sendingWords} onClick={sendWords}>
              확인
            </button>
          </div>
        </ModalShell>
      )}
      {ocrBlocked && <OcrUnavailableModal reason={ocrBlocked} onClose={() => setOcrBlocked(null)} />}
      <ExamSteps id={id} state={doc.state} current="record" beforeGo={saveWordThenGo} />
      <main className="wrap" style={editable ? { paddingBottom: 80 } : undefined}>
        {loggedOut && (
          <div className={styles.notice} role="alert">
            <span>
              <b>로그인이 풀려 저장하지 못하고 있습니다.</b> 적은 내용은 이 화면에 그대로 있습니다. 새 탭에서 로그인하면 이 화면은
              닫지 않아도 저장이 이어집니다.
            </span>
            <span className="sp" />
            <a className="btn sm pri" href="/login" target="_blank" rel="noopener noreferrer">
              새 탭에서 로그인
            </a>
          </div>
        )}
        {conflicted && (
          <div className={styles.notice} role="alert">
            <span>
              <b>다른 탭이나 화면에서 이 검사 기록이 먼저 바뀌었습니다.</b> 덮어쓰지 않도록 저장을 멈췄습니다. 어느 쪽을 쓸지 골라 주세요.
            </span>
            <span className="sp" />
            <button className="btn sm pri" onClick={loadLatest}>
              최신 기록 불러오기 (이 화면의 변경은 버림)
            </button>
            <button className="btn sm danger" onClick={keepMine}>
              이 화면 내용으로 덮어쓰기
            </button>
          </div>
        )}

        {haltedMsg && (
          <div className={styles.notice} role="alert">
            <span>
              <b>저장을 멈췄습니다.</b> {haltedMsg} 이 화면에서 고친 내용은 저장되지 않았습니다.
            </span>
            <span className="sp" />
            <button className="btn sm pri" onClick={loadLatest}>
              최신 기록 불러오기 (이 화면의 변경은 버림)
            </button>
          </div>
        )}

        {!editable && (
          <div className={styles.notice}>
            결과지 분석이 시작되어 검사 기록은 읽기만 할 수 있습니다.
            <span className="sp" />
            <button className="btn sm" onClick={reopen}>
              기록 고치기
            </button>
            <Link href={`/exams/${id}/analysis`} className="btn sm pri" onClick={(e) => saveWordThenGo(e, `/exams/${id}/analysis`)}>
              결과지 분석으로
            </Link>
          </div>
        )}

        {editable && (
          <div style={{ display: "flex", justifyContent: "flex-end", marginBottom: 8 }}>
            <button className="btn sm" disabled={checkingOcr} onClick={openOcr}>
              검사지 사진으로 입력 (시험)
            </button>
          </div>
        )}

        <div className={styles.cards}>
          <button
            className={styles.arrow}
            onClick={() => move(-1)}
            disabled={cardIndex === 0}
            aria-label="이전 카드"
            title="이전 카드 (←)"
          >
            ‹
          </button>
          <span className={styles.slider} style={{ "--i": cardIndex }}>
            {card}
          </span>
          {CARDS.map((c) => (
            <button
              key={c}
              className={`${styles.c} ${c === card ? styles.on : cardsWithResponses.has(c) ? styles.done : ""}`}
              onClick={() => setCard(c)}
            >
              {c}
            </button>
          ))}
          <button
            className={styles.arrow}
            onClick={() => move(1)}
            disabled={cardIndex === CARDS.length - 1}
            aria-label="다음 카드"
            title="다음 카드 (→)"
          >
            ›
          </button>
          <span className="sp" />
          <span className="ex">
            카드 {card} · 반응 {cardResponses.filter((r) => !isBlank(r)).length}개 · 전체 {filledCount}개
          </span>
        </div>

        {cardResponses.length === 0 && (
          <div className={styles.emptyCard}>
            카드 {card}에 적은 반응이 없습니다. 내담자가 반응하면 [+ 반응 추가]를 누르세요.
          </div>
        )}

        {cardResponses.map((r) => (
          <div key={r.id} className={`${styles.rblock} ${r.id === fresh ? styles.fresh : ""}`}>
            <div>
              <CardCanvas
                src={cardImage(card)}
                alt={`카드 ${card}`}
                width={480}
                editable={editable}
                marks={r.marks.map((m, i) => ({ ...m, label: i + 1 }))}
                wholeLabel={r.wholeW ? `W : ${r.no}` : null}
                onDraw={(shape) => draw(r, shape)}
              />
              {editable && (
                <div className={styles.tools}>
                  <button
                    className={`btn sm ${r.wholeW ? "pri" : ""}`}
                    onClick={() => change(r.id, { wholeW: !r.wholeW })}
                    title="잉크 반점 전체를 썼을 때만 누릅니다(흰 바탕 제외, 일부라도 빼면 W 아님)"
                  >
                    전체(W)
                  </button>
                  <button className="btn sm" onClick={() => removeLastMark(r)} disabled={!r.wholeW && r.marks.length === 0}>
                    마지막 표시 지우기
                  </button>
                  <span className={styles.rotation} role="group" aria-label="카드 방향">
                    <span className="ex">방향</span>
                    {ROTATIONS.map((o) => (
                      <button
                        key={o.label}
                        className={`btn sm ${(r.rotation ?? null) === o.value ? "pri" : ""}`}
                        title={o.title}
                        aria-pressed={(r.rotation ?? null) === o.value}
                        onClick={() => change(r.id, { rotation: o.value })}
                      >
                        {o.label}
                      </button>
                    ))}
                  </span>
                </div>
              )}
              {!editable && r.rotation && (
                <div className="ex">방향 {ROTATIONS.find((o) => o.value === r.rotation)?.label} ({ROTATIONS.find((o) => o.value === r.rotation)?.title})</div>
              )}
            </div>
            <div>
              <h4 className={styles.h4}>
                <span className={`pill ${r.no ? "p-blue" : "p-gray"}`}>{r.no ? `반응 ${r.no}` : "새 반응"}</span>
                카드 {card}
                {r.id === fresh && <span className="ex">· 새로 추가됨</span>}
                <span className="sp" />
                {editable && !(isBlank(r) && cardResponses.length === 1) && (
                  <button className="btn sm danger" onClick={() => removeResponse(r)}>
                    반응 지우기
                  </button>
                )}
              </h4>
              <label className={styles.field}>
                <span>반응</span>
                <textarea
                  className="input"
                  rows={2}
                  value={r.response || ""}
                  readOnly={!editable}
                  onChange={(e) => change(r.id, { response: e.target.value })}
                  placeholder="내담자가 말한 그대로 적습니다"
                  autoFocus={r.id === fresh}
                />
              </label>
              <label className={styles.field}>
                <span>질문 단계</span>
                <textarea
                  className="input"
                  rows={3}
                  value={r.inquiry || ""}
                  readOnly={!editable}
                  onChange={(e) => change(r.id, { inquiry: e.target.value })}
                  placeholder="어디에서, 무엇 때문에 그렇게 보였는지"
                />
              </label>
            </div>
          </div>
        ))}

        {editable && (
          <>
            <div className={styles.addrow}>
              <button
                className="btn"
                onClick={addResponse}
                disabled={lastBlank}
                title={lastBlank ? "방금 추가한 반응에 아무것도 적지 않았습니다. 먼저 적어 주세요." : undefined}
              >
                + 반응 추가
              </button>
            </div>
            <p className={`ex ${styles.help}`}>
              그림 위를 마우스로 끌어 동그라미를 그리면 그린 순서대로 1, 2, 3 번호가 붙습니다. 반응 하나에 여러 곳을 그려도 반응영역은
              하나로 정해집니다(그린 곳을 합친 범위).
              <br />
              [전체(W)]는 내담자가 <b>잉크 반점 전체</b>를 썼을 때만 누릅니다. 흰 바탕은 W에 들지 않고, 반점의 일부라도 빼고 말했다면 W가
              아닙니다. 여러 곳을 짚었다고 W가 되지는 않으니, 그때는 쓴 부분을 동그라미로 그려 주세요. 버튼을 누르지 않고 반점 전체를 크게
              감싸도 W로 판정합니다.
              <br />
              [전체(W)]를 누른 뒤에도 내담자가 짚은 부분(예: 눈, 입)을 그릴 수 있습니다. 반응영역은 W 그대로이고, 흰 공간(S)을 썼는지
              판단할 때만 씁니다. 흰 공간 자체를 본 반응(예: 가운데 흰 부분이 로켓)은 그 흰 부분을 그리면 됩니다.
              <br />
              적은 내용은 자동 저장됩니다.
            </p>
          </>
        )}
      </main>
      {editable && (
        <>
          <button
            className={`btn ${styles.sideNav} ${styles.sidePrev}`}
            onClick={() => move(-1)}
            disabled={cardIndex === 0}
            aria-label="이전 카드"
            title="이전 카드 (←)"
          >
            <span className={styles.glyph} aria-hidden="true">‹</span>
            이전 카드
          </button>
          <button
            className={`btn ${styles.sideNav} ${styles.sideNext}`}
            onClick={() => move(1)}
            disabled={cardIndex === CARDS.length - 1}
            aria-label="다음 카드"
            title="다음 카드 (→)"
          >
            다음 카드
            <span className={styles.glyph} aria-hidden="true">›</span>
          </button>
        </>
      )}
      {editable && (
        <footer className={styles.footer}>
          {doc.state === "WRITING" ? (
            <button
              className={`btn pri ${styles.finish}`}
              onClick={complete}
              title="[검사 완료]를 누르면 기록이 저장됩니다. 이때 AI 분석은 실행되지 않습니다."
            >
              검사 완료
            </button>
          ) : (
            <Link href={`/exams/${id}/analysis`} className={`btn pri ${styles.finish}`} onClick={(e) => saveWordThenGo(e, `/exams/${id}/analysis`)}>
              결과지 분석
            </Link>
          )}
        </footer>
      )}
    </>
  );
}
