"use client";

import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import OcrLeaveModal from "@/components/OcrLeaveModal";
import OcrLimitModal from "@/components/OcrLimitModal";
import OcrUnavailableModal from "@/components/OcrUnavailableModal";
import TopBar from "@/components/TopBar";
import { api, CARDS } from "@/lib/api";
import { askNotifyPermission, notify } from "@/lib/notify";
import { shrinkImage } from "@/lib/shrinkImage";
import { useLeaveWarning } from "@/lib/useLeaveWarning";
import styles from "./ocr.module.css";

const STATUS_LABEL = { PENDING: "대기 중", RUNNING: "읽는 중", DONE: "읽기 완료", FAILED: "실패", CONFIRMED: "기록에 추가함" };
const UNKNOWN = 0; // 카드 번호를 읽지 못한 행을 모아 보는 칸
const MAX_PHOTOS = 10;
// 함께 올리는 사진을 묶는 번호. randomUUID는 http로 접속하면 없어서 쓰지 않는다
const newBatch = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
const POLL_MS = 1500;
const POLL_RETRY_MS = [1500, 3000, 6000, 8000, 8000]; // 상태 확인이 실패하면 이만큼씩 쉬었다가 다시 확인한다(모두 실패해야 멈춘다)
const ACCEPTED_TYPES = ["image/jpeg", "image/png"];
const DOCUMENT_TYPES = ".docx,.hwpx,.pdf,.txt"; // hwpx는 브라우저가 파일 종류를 몰라 확장자로 거른다
const isDocument = (f) => DOCUMENT_TYPES.split(",").some((ext) => f.name.toLowerCase().endsWith(ext));
const LEAVE_MESSAGE = "읽은 결과를 아직 기록에 추가하지 않았습니다. 이 화면을 벗어나면 고친 내용이 사라집니다. 벗어날까요?";

const validCard = (n) => Number.isInteger(Number(n)) && Number(n) >= 1 && Number(n) <= 10;

// 초안(AI가 읽은 결과) → 화면에서 고칠 수 있는 행. 한 사진에 카드가 여러 개일 수 있어 행마다 카드 번호를 가진다.
const toRows = (result) => {
  const cards = result?.cards || (result?.responses ? [{ cardNo: result.cardNo, responses: result.responses }] : []);
  let key = 0;
  return cards.flatMap((c) =>
    (c.responses || []).map((r) => ({
      key: key++,
      card: validCard(c.cardNo) ? Number(c.cardNo) : UNKNOWN,
      responseText: r.responseText || "",
      inquiryText: r.inquiryText || "",
      needsReview: !!r.needsReview || !(r.responseText || "").trim(),
      note: r.note || "",
    })),
  );
};

const formatSize = (bytes) => (bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)}MB` : `${Math.max(1, Math.round(bytes / 1024))}KB`);

const busyOf = (it) => !!it.job && (it.job.status === "PENDING" || it.job.status === "RUNNING");

// 검사지 사진 읽기: 사진 여러 장(각각 카드가 여러 개여도 된다)을 올리면 AI가 읽은 초안이 카드별로 합쳐져 나오고,
// 검사자가 사진과 비교해 고친 뒤 "기록에 추가"를 눌러야만 검사 기록에 들어간다.
// importMode: 불러오기 화면(app/exams/[id]/import). 사진 대신 문서를 받고 줄이기·미리보기가 없다
export default function OcrPage({ importMode = false }) {
  const noun = importMode ? "파일" : "사진"; // 두 낱말은 붙는 조사가 같다
  const unit = importMode ? "개" : "장";
  const analyzeLabel = importMode ? "문서 분석" : "이미지 분석";
  const { id } = useParams();
  const router = useRouter();
  const [blocked, setBlocked] = useState(null); // 사진 읽기를 쓸 수 없을 때 그 이유. 값이 있으면 사진을 더 읽을 수 없다
  const [checked, setChecked] = useState(false);
  const [quota, setQuota] = useState({ limit: 0, used: 0 }); // 계정당 사진 읽기 한도(0이면 제한 없음)와 쓴 횟수
  const [quotaNotice, setQuotaNotice] = useState(false); // 들어올 때 한도를 알리는 창
  const refreshQuota = () => api.getOcrStatus().then((s) => {
    setQuota({ limit: s.limit || 0, used: s.used || 0 });
    if (s.reason === "AI_QUOTA_EXHAUSTED") setBlocked(s.reason); // AI 사용량이 바닥나면 더 올리지 못하게 막는다
  }).catch(() => {});
  // 이 화면에서는 이전에 올려 둔 사진 목록을 되살리지 못하므로, 들어올 때 서버에 남은 작업을 지운다. 올리기 전에 끝나야 한다
  const cleanup = useRef(Promise.resolve());

  useEffect(() => {
    api
      .getOcrStatus()
      .then((s) => {
        setBlocked(s.available ? null : s.reason || "UNKNOWN");
        setQuota({ limit: s.limit || 0, used: s.used || 0 });
        setQuotaNotice(!importMode && s.available && s.limit > 0); // 한도 안내 창의 문구는 사진 기준이다
      })
      .catch(() => setBlocked("UNKNOWN"))
      .finally(() => setChecked(true));
    cleanup.current = api.discardOpenOcr(id).catch(() => {}); // 실패해도 화면은 쓸 수 있다
  }, [id, importMode]);
  // 사진마다 { id, file, preview, job, rows, error }. 사진 순서가 곧 읽은 순서다.
  const [items, setItems] = useState([]);
  const shrinking = useRef(new Set());
  const [tab, setTab] = useState(1);
  const [error, setError] = useState("");
  const [isDragging, setIsDragging] = useState(false);
  const [saving, setSaving] = useState(false);
  const [added, setAdded] = useState(null);
  const [leaveAsk, setLeaveAsk] = useState(false); // 읽은 결과를 두고 기록 화면으로 나가려 할 때 묻는 창
  const timers = useRef({});
  const gone = useRef(new Set()); // 목록에서 지운 사진. 상태 확인을 더 이어 가지 않는다
  const alive = useRef(true); // 화면을 떠난 뒤에는 상태 확인을 이어 가지 않는다
  const nextId = useRef(1);
  const nextKey = useRef(1000);
  const draftRef = useRef(null); // 초안 제목. 누른 버튼이 꺼지거나 없어질 때 포커스를 받는다
  const saveRef = useRef(null);
  const recordLinkRef = useRef(null);
  const previews = useRef({});
  const fileRef = useRef(null); // 사진 선택 칸
  const addRowRef = useRef(null);

  useEffect(() => {
    alive.current = true; // 개발 모드(StrictMode)는 효과를 한 번 지웠다 다시 켠다
    return () => {
      alive.current = false;
    };
  }, []);

  useEffect(
    () => () => {
      Object.values(timers.current).forEach(clearTimeout);
      Object.values(previews.current).forEach((u) => URL.revokeObjectURL(u));
    },
    [],
  );

  const patch = (itemId, p) => setItems((list) => list.map((it) => (it.id === itemId ? { ...it, ...(typeof p === "function" ? p(it) : p) } : it)));

  const addFiles = (files) => {
    setError("");
    const all = Array.from(files || []);
    const picked = all.filter((f) => (importMode ? isDocument(f) : ACCEPTED_TYPES.includes(f.type)));
    if (picked.length < all.length) setError(importMode ? "docx, hwpx, pdf, txt 파일만 불러올 수 있습니다." : "JPEG 또는 PNG 사진만 올릴 수 있습니다.");
    setItems((list) => {
      const room = MAX_PHOTOS - list.length;
      if (picked.length > room) setError(`${noun}은 한 번에 최대 ${MAX_PHOTOS}${unit}까지 올릴 수 있습니다.`);
      const add = picked.slice(0, Math.max(0, room)).map((file) => {
        const itemId = nextId.current++;
        if (!importMode) previews.current[itemId] = URL.createObjectURL(file);
        return { id: itemId, file, originalSize: file.size, shrink: importMode ? "done" : "pending", preview: previews.current[itemId], job: null, rows: [], error: "" };
      });
      return [...list, ...add];
    });
  };

  const handleDrop = (e) => {
    e.preventDefault();
    setIsDragging(false);
    if (!blocked && items.length < MAX_PHOTOS) addFiles(e.dataTransfer.files);
  };

  // 고른 사진을 바로 줄여서, 목록에 줄어든 용량을 보여 준다(올릴 때도 같은 파일을 쓴다)
  const shrinkItem = async (it) => {
    try {
      patch(it.id, { file: await shrinkImage(it.file), shrink: "done" });
    } catch (e) {
      patch(it.id, { error: e.message, shrink: "done" });
    }
  };

  useEffect(() => {
    items.filter((it) => it.shrink === "pending" && !shrinking.current.has(it.id)).forEach((it) => {
      shrinking.current.add(it.id); // 개발 모드(StrictMode)에서 효과가 두 번 돌아도 한 번만 줄인다
      patch(it.id, { shrink: "running" });
      shrinkItem(it);
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [items]);

  const removeItem = async (itemId) => {
    const target = items.find((it) => it.id === itemId);
    if (target?.job) {
      try {
        await api.deleteOcr(target.job.id);
      } catch (e) {
        if (e.status !== 404) {
          setError(e.message); // 서버에서 지우지 못하면 화면에도 남겨 다시 시도할 수 있게 한다
          return;
        }
      }
    }
    clearTimeout(timers.current[itemId]);
    gone.current.add(itemId);
    if (previews.current[itemId]) URL.revokeObjectURL(previews.current[itemId]);
    delete previews.current[itemId];
    flushSync(() => setItems((list) => list.filter((it) => it.id !== itemId)));
    fileRef.current?.focus(); // 누른 [삭제]가 없어진다. 꺼져 있던 사진 선택 칸이 켜질 수 있어 그린 뒤에 옮긴다
  };

  const move = (itemId, dir) =>
    setItems((list) => {
      const i = list.findIndex((it) => it.id === itemId);
      const j = i + dir;
      if (i < 0 || j < 0 || j >= list.length) return list;
      const copy = [...list];
      [copy[i], copy[j]] = [copy[j], copy[i]];
      return copy;
    });

  // ↑↓를 누른 뒤에도 그 사진에 남는다. 맨 끝에 닿아 누른 버튼이 꺼지면 반대쪽 버튼으로 옮긴다
  const pressMove = (button, itemId, dir) => {
    flushSync(() => move(itemId, dir));
    (button.disabled ? (dir < 0 ? button.nextElementSibling : button.previousElementSibling) : button).focus();
  };

  // 서버에서 받은 작업 상태를 사진에 반영한다. 끝났으면 true
  const applyJob = (itemId, j) => {
    if (j.status === "PENDING" || j.status === "RUNNING") {
      patch(itemId, { job: j, error: "" });
      return false;
    }
    patch(itemId, {
      job: j,
      error: "",
      rows: j.status === "DONE" ? toRows(j.result).map((r) => ({ ...r, key: `${itemId}-${r.key}` })) : [],
    });
    if (j.status === "FAILED") refreshQuota(); // AI 사용량이 바닥나서 실패했으면 이어서 올리지 못하게 막는다
    return true;
  };

  // 작업 상태를 1.5초마다 확인한다. 네트워크가 잠깐 끊겨도 바로 포기하지 않고 몇 번 다시 확인한다.
  const poll = (itemId, jobId, failures = 0) => {
    if (!alive.current || gone.current.has(itemId)) return; // 화면을 떠났거나 지운 사진이면 타이머를 새로 만들지 않는다
    clearTimeout(timers.current[itemId]);
    api
      .getOcr(jobId)
      .then((j) => {
        if (!alive.current || gone.current.has(itemId)) return;
        if (!applyJob(itemId, j)) timers.current[itemId] = setTimeout(() => poll(itemId, jobId), POLL_MS);
      })
      .catch((e) => {
        if (!alive.current || gone.current.has(itemId)) return;
        if (e.status === 404) {
          // 서버에 작업이 없다(다른 곳에서 지워짐). 새로 읽을 수 있게 작업 연결을 끊는다
          patch(itemId, { job: null, error: `서버에 이 ${noun}의 읽기 작업이 없습니다. '다시 읽기'를 눌러 주세요.` });
        } else if (failures < POLL_RETRY_MS.length) {
          timers.current[itemId] = setTimeout(() => poll(itemId, jobId, failures + 1), POLL_RETRY_MS[failures]);
        } else {
          patch(itemId, { error: "읽는 상태를 확인하지 못했습니다. 서버에서는 계속 읽는 중일 수 있으니 '상태 다시 확인'을 눌러 주세요." });
        }
      });
  };

  const readOne = async (it, batch) => {
    clearTimeout(timers.current[it.id]);
    // 이미 올린 작업이 있으면 새로 올리기 전에 그 작업의 상태부터 본다(같은 사진이 두 번 읽히는 것을 막는다)
    if (it.job && it.job.status !== "FAILED") {
      patch(it.id, { error: "" });
      try {
        const j = await api.getOcr(it.job.id);
        if (!applyJob(it.id, j)) poll(it.id, j.id);
        return;
      } catch (e) {
        if (e.status !== 404) {
          patch(it.id, { error: e.message });
          return; // 상태를 모르면 새로 올리지 않는다
        }
        // 서버에 작업이 없으면 아래에서 새로 올린다
      }
    } else if (it.job) {
      api.deleteOcr(it.job.id).catch(() => {}); // 실패한 작업은 치운다(열려 있는 사진 10장 제한에서도 빠진다)
    }
    patch(it.id, { job: null, rows: [], error: "" });
    try {
      await cleanup.current;
      const j = await (importMode ? api.uploadDocument : api.uploadOcr)(id, it.file, batch);
      patch(it.id, { job: j, startedAt: Date.now() });
      poll(it.id, j.id);
    } catch (e) {
      patch(it.id, { error: e.message });
    } finally {
      refreshQuota(); // 쓴 횟수를 다시 받는다(올리기에 실패해도 한도를 모두 쓴 경우가 있다)
    }
  };

  const readAll = () => {
    askNotifyPermission(); // 다른 탭에서 기다려도 끝나면 알려 줄 수 있게 허용을 묻는다
    setAdded(null);
    setError("");
    const batch = newBatch();
    items.filter((it) => !it.job && !it.error).forEach((it) => readOne(it, batch));
    draftRef.current?.focus(); // 누른 [이미지 분석]이 꺼진다
  };

  // 사진 순서대로 합친 행. 카드 안에서의 순서는 사진 순서, 사진 안의 순서다.
  // 이미 기록에 추가한 사진의 행(locked)은 화면에 남겨 두되 읽기 전용이고, 다시 저장하는 대상에서는 뺀다(중복 저장 방지).
  const rows = items.flatMap((it) =>
    it.rows.map((r) => ({ ...r, itemId: it.id, photo: items.indexOf(it) + 1, locked: it.job?.status === "CONFIRMED" })),
  );
  const openRows = rows.filter((r) => !r.locked);

  const editRow = (itemId, key, p) =>
    patch(itemId, (it) => ({ rows: it.rows.map((r) => (r.key === key ? { ...r, ...p } : r)) }));
  const focusRow = (key) => document.getElementById(`ocr-${key}`)?.focus();
  const removeRow = (itemId, key) => {
    const list = shown.filter((r) => !r.locked);
    const i = list.findIndex((r) => r.key === key);
    const near = list[i + 1] ?? list[i - 1];
    // 누른 [삭제]가 없어지므로 옆 행으로, 이 카드에 남는 행이 없으면 [+ 행 추가]로 옮긴다(표까지 사라지면 사진 선택으로)
    if (near) focusRow(near.key);
    else (rows.length > 1 ? addRowRef : fileRef).current?.focus();
    patch(itemId, (it) => ({ rows: it.rows.filter((r) => r.key !== key) }));
  };
  const addRow = () => {
    const target = items.find((it) => it.job?.status === "DONE");
    if (!target) return;
    patch(target.id, (it) => ({
      rows: [...it.rows, { key: `${target.id}-${nextKey.current++}`, card: tab, responseText: "", inquiryText: "", needsReview: false, note: "" }],
    }));
  };

  const doneItems = items.filter((it) => it.job?.status === "DONE");
  const confirmedAll = items.length > 0 && items.every((it) => it.job?.status === "CONFIRMED");
  const reviewing = doneItems.length > 0;
  const anyBusy = items.some(busyOf);
  const anyFailed = items.some((it) => it.job?.status === "FAILED" || it.error);
  const notStarted = items.some((it) => !it.job && !it.error);
  // 스크린 리더에 알릴 말. 진행 상자는 0.5초마다 글자가 바뀌어 알림 영역으로 쓰지 않는다. 실패는 아래 role="alert" 문구가 알린다
  const announce = anyBusy
    ? `${noun}을 읽고 있습니다.`
    : added
      ? `반응 ${added.n}개를 기록에 추가했습니다.`
      : reviewing
        ? `${noun} 읽기가 끝났습니다.`
        : "";

  // 읽은 결과를 기록에 추가하기 전에 화면을 떠나려 하면 경고한다.
  // 기록 화면 링크는 아래의 안내 창(OcrLeaveModal)이 묻으므로 제외한다
  useLeaveWarning(reviewing, LEAVE_MESSAGE, `/exams/${id}/record`, true);

  // 진행률: 서버는 중간 진행도를 알려 주지 않으므로, 끝난 사진은 100%, 읽는 중인 사진은 걸린 시간으로 어림한 값(최대 90%)을 쓴다.
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!anyBusy) return;
    const t = setInterval(() => setNow(Date.now()), 500);
    return () => clearInterval(t);
  }, [anyBusy]);
  const started = items.filter((it) => it.job || it.error);

  // 올린 사진을 모두 읽었으면(읽는 중이던 것이 하나도 안 남았으면) 한 번 알린다
  const wasBusy = useRef(false);
  useEffect(() => {
    if (anyBusy) {
      wasBusy.current = true;
    } else if (wasBusy.current) {
      wasBusy.current = false;
      const failed = started.filter((it) => it.job?.status === "FAILED" || it.error).length;
      notify(
        `${noun} 읽기가 끝났습니다`,
        failed ? `${started.length}${unit} 중 ${failed}${unit}는 읽지 못했습니다. 화면에서 확인해 주세요.` : `${noun} ${started.length}${unit}를 모두 읽었습니다. 결과를 확인해 주세요.`
      );
    }
  }, [anyBusy]); // eslint-disable-line react-hooks/exhaustive-deps
  const finished = started.filter((it) => !busyOf(it)).length;
  const progress = started.length
    ? started.reduce((sum, it) => {
        if (!busyOf(it)) return sum + 1;
        const secs = Math.max(0, now - (it.startedAt || now)) / 1000;
        return sum + 0.9 * (1 - Math.exp(-secs / 25));
      }, 0) / started.length
    : 0;
  const isShrinking = items.some((it) => it.shrink === "pending" || it.shrink === "running");

  const count = (n) => rows.filter((r) => r.card === n).length;
  const needsCheck = (n) => rows.some((r) => r.card === n && r.needsReview);
  // 반응이 있는 카드만 경고(확인 필요)와 정상으로 나눈다. 반응이 없는 카드는 색을 칠하지 않는다
  const statusOf = (n) => (count(n) === 0 ? "" : needsCheck(n) ? styles.tabWarn : styles.tabOk);
  const shown = rows.filter((r) => r.card === tab);
  const filled = openRows.filter((r) => r.responseText.trim());
  const unassigned = filled.filter((r) => r.card === UNKNOWN);
  const reviewLeft = filled.filter((r) => r.needsReview).length;
  const isTooLong = (r) => !r.locked && r.responseText.length > 200;
  // 다른 카드 탭에 있어도 찾아갈 수 있게 카드와 행 번호(탭 안에서 보이는 번호)를 적는다
  const longRows = rows.filter(isTooLong).map((r) => {
    const no = rows.filter((x) => x.card === r.card).indexOf(r) + 1;
    return `${r.card === UNKNOWN ? "카드 미확인" : `${CARDS[r.card - 1]}번 카드`} ${no}번`;
  });
  const tooLong = longRows.length > 0;
  const cardsInUse = [...new Set(filled.map((r) => r.card))].filter((n) => n !== UNKNOWN).sort((a, b) => a - b);
  const everyRowBlank = reviewing && openRows.length > 0 && filled.length === 0;
  const canSave = reviewing && !anyBusy && !anyFailed && !notStarted && filled.length > 0 && !tooLong && unassigned.length === 0 && !saving;

  // 처음 읽힌 카드로 탭을 옮긴다
  const firstCard = rows.find((r) => r.card !== UNKNOWN)?.card;
  const hasUnknown = count(UNKNOWN) > 0;
  const tabRef = useRef(false);
  useEffect(() => {
    if (!reviewing) {
      tabRef.current = false;
      return;
    }
    if (!tabRef.current && !anyBusy) {
      tabRef.current = true;
      setTab(firstCard || (hasUnknown ? UNKNOWN : 1));
    }
  }, [reviewing, anyBusy, firstCard, hasUnknown]);

  // 저장이 끝나면 다음에 할 일인 기록 화면 링크로 옮긴다
  useEffect(() => {
    if (added) recordLinkRef.current?.focus();
  }, [added]);

  const save = async () => {
    draftRef.current?.focus(); // 저장하는 동안 버튼이 꺼진다
    setSaving(true);
    setError("");
    try {
      const cards = cardsInUse.map((n) => ({
        cardNo: n,
        responses: filled.filter((r) => r.card === n).map((r) => ({ responseText: r.responseText, inquiryText: r.inquiryText })),
      }));
      const res = await api.confirmOcr(
        doneItems.map((it) => it.job.id),
        cards,
      );
      setAdded({ n: res.added, cards: cardsInUse });
      setItems((list) => list.map((it) => (it.job?.status === "DONE" ? { ...it, job: { ...it.job, status: "CONFIRMED" } } : it)));
    } catch (e) {
      setError(e.message);
      flushSync(() => setSaving(false)); // 버튼이 다시 켜진 뒤에 돌아간다
      saveRef.current?.focus();
    } finally {
      setSaving(false);
    }
  };

  const tabs = [...CARDS.map((c, i) => ({ n: i + 1, label: c })), ...(hasUnknown ? [{ n: UNKNOWN, label: "카드 미확인" }] : [])];
  const dummy = items.some((it) => it.job?.model === "dummy");
  const editable = reviewing && !confirmedAll;

  if (!checked) return <TopBar />;
  // 올린 사진이 있으면 화면을 남긴다. 도중에 AI 사용량이 바닥나도 읽어 둔 결과는 기록에 추가할 수 있어야 한다
  if (blocked && items.length === 0) {
    return (
      <>
        <TopBar />
        <OcrUnavailableModal reason={blocked} closeLabel="기록 화면으로" onClose={() => router.push(`/exams/${id}/record`)} />
      </>
    );
  }

  return (
    <>
      <TopBar logoutWarning={reviewing ? LEAVE_MESSAGE : undefined} />
      {leaveAsk && <OcrLeaveModal onCancel={() => setLeaveAsk(false)} onLeave={() => router.push(`/exams/${id}/record`)} />}
      {quotaNotice && <OcrLimitModal limit={quota.limit} used={quota.used} onClose={() => setQuotaNotice(false)} />}
      <main id="main" className="wrap">
        {/* 내용이 바뀌기 전부터 화면에 있어야 읽힌다 */}
        <div className="sr-only" role="status">
          {announce}
        </div>
        <div className={styles.head}>
          <h1>{importMode ? "문서 불러오기" : "검사지 사진으로 입력"}</h1>
          {quota.limit > 0 && (
            <span className="ex" title="개발·시험 중에는 계정당 사진 읽기 횟수를 제한합니다">
              {importMode ? "AI 읽기 남은 횟수(사진 읽기와 함께 셉니다)" : "사진 읽기 남은 횟수"} <b>{Math.max(0, quota.limit - quota.used)}</b> / {quota.limit}
            </span>
          )}
          <Link
            href={`/exams/${id}/record`}
            className="btn sm"
            onClick={(e) => {
              if (!reviewing || e.metaKey || e.ctrlKey || e.shiftKey || e.button) return; // 결과가 없거나 새 탭으로 여는 클릭은 그대로 둔다
              e.preventDefault();
              setLeaveAsk(true);
            }}
          >
            ← 기록 화면으로
          </Link>
        </div>

        <div className={styles.warn}>
          <b>개인정보 주의</b>{" "}
          {importMode
            ? "파일에서 뽑은 글자가 AI 서비스(외부)로 전송됩니다. 이름·연락처·기관명은 자동으로 가리지만 빠뜨릴 수 있습니다. 지금은 시험 단계이니 실제 내담자의 자료는 올리지 말고 가짜 데이터로만 쓰세요."
            : "올린 사진은 AI 서비스(외부)로 전송됩니다. 지금은 시험 단계이니 실제 내담자의 사진은 올리지 말고 가짜 데이터로만 쓰세요."}
          <br />
          AI가 읽은 결과는 <b>초안</b>이며, 아래에서 {noun}과 비교해 고치고 &quot;기록에 추가&quot;를 눌러야 검사 기록에 들어갑니다. 영역 표시와 부호는 AI가 정하지 않으니 기록 화면에서 직접 기록하세요.
        </div>

        <div className={styles.row}>
          <label
            className={`${styles.pick} ${isDragging ? styles.dragging : ""} ${blocked || items.length >= MAX_PHOTOS ? styles.pickOff : ""}`}
            onDragOver={(e) => {
              e.preventDefault();
              setIsDragging(true);
            }}
            onDragLeave={() => setIsDragging(false)}
            onDrop={handleDrop}
          >
            <span className={styles.pickIcon} aria-hidden="true">
              ＋
            </span>
            <b>{isDragging ? "여기에 놓으세요" : `${noun} 선택`}</b>
            <span className={styles.pickSub}>클릭하거나 {noun}을 여기로 끌어다 놓으세요 ({importMode ? "DOCX·HWPX·PDF·TXT" : "JPEG·PNG"})</span>
            <input
              ref={fileRef}
              type="file"
              multiple
              accept={importMode ? DOCUMENT_TYPES : "image/jpeg,image/png"}
              onChange={(e) => {
                addFiles(e.target.files);
                e.target.value = ""; // 지운 사진을 다시 골라도 change가 나게 비운다. 칸을 새로 그리면 포커스가 사라진다
              }}
              disabled={!!blocked || items.length >= MAX_PHOTOS}
              className={styles.fileInput}
            />
          </label>
          <button className="btn pri" disabled={!!blocked || !notStarted || anyBusy || isShrinking} onClick={readAll}>
            {anyBusy ? "분석 중…" : `${analyzeLabel}${items.length ? ` (${items.filter((it) => !it.job && !it.error).length}${unit})` : ""}`}
          </button>
        </div>
        {items.length > 0 && (
          <ul className={styles.files} aria-label={`선택한 ${noun}`}>
            {items.map((it, i) => (
              <li key={it.id}>
                <span className={styles.fileNo}>{i + 1}</span>
                <span className={styles.fileName}>{it.file.name}</span>
                <span className={styles.fileSize}>
                  {it.shrink === "pending" || it.shrink === "running"
                    ? "줄이는 중…"
                    : it.file.size < it.originalSize
                      ? `${formatSize(it.originalSize)} → ${formatSize(it.file.size)}`
                      : formatSize(it.file.size)}
                </span>
              </li>
            ))}
          </ul>
        )}
        <p className={styles.hint}>
          {importMode
            ? `DOCX·HWPX·PDF·TXT, 한 개 10MB 이하, 글 3만 자 이하, 최대 ${MAX_PHOTOS}개. 파일 순서대로 합쳐집니다. 스캔해서 그림만 있는 PDF와 HWP·DOC 파일은 읽지 못합니다.`
            : `JPEG·PNG, 한 장 10MB 이하, 최대 ${MAX_PHOTOS}장. 검사지가 여러 장이면 모두 골라 올리세요. 사진 순서대로 합쳐지니 순서를 확인해 주세요. 로고·바닥글만 있는 쪽이 섞여 있어도 됩니다(읽을 반응이 없다고 나옵니다).`}
        </p>
        {blocked && (
          <div className={styles.err} role="alert">
            AI 사용량(토큰)을 모두 써서 더는 {noun}을 읽을 수 없습니다. 이미 읽은 결과는 읽지 못한 {noun}을 삭제한 뒤 기록에 추가할 수 있습니다.
          </div>
        )}
        {error && <div className={styles.err} role="alert">{error}</div>}
        {dummy && (
          <div className={styles.err}>
            <b>시험용 더미 모드입니다.</b> 서버가 AI를 호출하지 않고 고정된 예시 결과를 돌려줍니다. 올린 {noun}을 읽은 결과가 아닙니다. 실제로 읽으려면 AI 서버(ai-server)를 켜고,
            백엔드를 환경 변수 INKSIGHT_AI_OCR_PROVIDER=server로 다시 시작하세요.
          </div>
        )}

        {anyBusy && (
          <div className={styles.reading}>
            <svg className={styles.blob} viewBox="0 0 64 64" aria-hidden="true">
              <path className={styles.blobBody} d="M32 4C32 4 12 26 12 40a20 20 0 0 0 40 0C52 26 32 4 32 4z" />
              <g className={styles.eyes}>
                <circle cx="25" cy="40" r="3.2" />
                <circle cx="39" cy="40" r="3.2" />
              </g>
              <path className={styles.smile} d="M26 48q6 5 12 0" />
            </svg>
            <div className={styles.readingBody}>
              <b>{noun}을 꼼꼼히 읽고 있어요{".".repeat((Math.floor(now / 500) % 3) + 1)}</b>
              <div
                className={styles.bar}
                role="progressbar"
                aria-valuemin={0}
                aria-valuemax={100}
                aria-valuenow={Math.round(progress * 100)}
                aria-label="분석 진행률"
              >
                <span style={{ width: `${Math.round(progress * 100)}%` }} />
              </div>
              <span className={styles.hint}>
                {finished}/{started.length}{unit} 완료 · {Math.round(progress * 100)}% (예상치입니다)
              </span>
            </div>
          </div>
        )}

        <div className={styles.cols}>
          <section>
            <h2>{noun} {items.length > 0 && `(${items.length}${unit})`}</h2>
            {items.length === 0 && <p className={styles.hint}>선택한 {noun}이 여기에 보입니다.</p>}
            <ol className={styles.photos}>
              {items.map((it, i) => (
                <li key={it.id}>
                  <div className={styles.rowHead}>
                    <b tabIndex={-1}>{i + 1}번 {noun}</b>
                    {it.job && <span className={`${styles.badge} ${styles[it.job.status]}`}>{STATUS_LABEL[it.job.status]}</span>}
                    {it.job?.status === "DONE" && it.rows.length === 0 && <span className={styles.memo}>{importMode ? "읽을 반응이 없습니다" : "읽을 반응이 없는 쪽입니다"}</span>}
                    <span className="sp" />
                    {!it.job && !it.error && !anyBusy && (
                      <>
                        <button className="btn sm" disabled={i === 0} onClick={(e) => pressMove(e.currentTarget, it.id, -1)} aria-label={`${i + 1}번 ${noun} 위로 옮기기`}>
                          ↑
                        </button>
                        <button className="btn sm" disabled={i === items.length - 1} onClick={(e) => pressMove(e.currentTarget, it.id, 1)} aria-label={`${i + 1}번 ${noun} 아래로 옮기기`}>
                          ↓
                        </button>
                      </>
                    )}
                    {/* 이미 올린 작업의 상태 확인은 AI를 부르지 않으므로 막지 않는다 */}
                    {(it.job?.status === "FAILED" || it.error) && (
                      <button
                        className="btn sm"
                        disabled={!!blocked && !(it.job && it.job.status !== "FAILED")}
                        onClick={(e) => {
                          e.currentTarget.parentElement.querySelector("b").focus(); // 누른 버튼이 없어지므로 사진 제목으로 옮긴다
                          readOne(it, newBatch()); // 다시 읽기는 새로 1회다
                        }}
                        aria-label={`${i + 1}번 ${noun} ${it.job && it.job.status !== "FAILED" ? "상태 다시 확인" : "다시 읽기"}`}
                      >
                        {it.job && it.job.status !== "FAILED" ? "상태 다시 확인" : "다시 읽기"}
                      </button>
                    )}
                    {!busyOf(it) && it.job?.status !== "CONFIRMED" && (
                      <button className="btn sm danger" onClick={() => removeItem(it.id)} aria-label={`${i + 1}번 ${noun} 삭제`}>
                        삭제
                      </button>
                    )}
                  </div>
                  {importMode ? (
                    <p className={styles.hint}>{it.file.name}</p>
                  ) : (
                    <>
                  {/* 화면을 확대해도 사진은 절반 폭이라 잘 안 커진다. 원본은 새 탭에서 크게 본다(읽은 결과는 이 탭에 남는다) */}
                  <a href={it.preview} target="_blank" className={styles.zoom}>
                    {/* eslint-disable-next-line @next/next/no-img-element -- 브라우저 안의 미리보기(blob 주소)라 next/image를 쓸 수 없다 */}
                    <img src={it.preview} alt={`${i + 1}번 ${noun}`} className={styles.img} />
                    <span>원본 크게 보기 (새 탭)</span>
                  </a>
                    </>
                  )}
                  {it.job?.status === "FAILED" && <div className={styles.err}>{it.job.error}</div>}
                  {it.error && <div className={styles.err}>{it.error}</div>}
                  {it.job?.model && (
                    <p className={styles.hint}>
                      {it.job.model} · 입력 {it.job.inputTokens ?? 0} / 출력 {it.job.outputTokens ?? 0} 토큰
                    </p>
                  )}
                  {it.job?.result && (
                    <details className={styles.raw}>
                      <summary>AI 원본 결과(JSON) 보기</summary>
                      <pre className={styles.json}>{JSON.stringify(it.job.result, null, 2)}</pre>
                    </details>
                  )}
                </li>
              ))}
            </ol>
          </section>
          <section>
            <h2 ref={draftRef} tabIndex={-1}>
              AI가 읽은 초안 {confirmedAll && <span className={`${styles.badge} ${styles.CONFIRMED}`}>기록에 추가함</span>}
            </h2>
            {items.length === 0 && <p className={styles.hint}>아직 읽은 결과가 없습니다.</p>}
            {anyBusy && <p className={styles.hint}>{noun}을 읽는 중입니다. 잠시 기다려 주세요…</p>}
            {anyFailed && <div className={styles.err} role="alert">읽지 못한 {noun}이 있습니다. {blocked ? "삭제해야" : "다시 읽거나 삭제해야"} 기록에 추가할 수 있습니다.</div>}
            {everyRowBlank && <div className={styles.err} role="alert">{importMode ? "파일에서 반응 기록을 찾지 못했습니다. 반응이 적힌 파일인지 확인해 주세요." : "사진에서 글을 읽지 못했습니다. 더 밝고 선명하게 다시 찍어 올려 주세요."}</div>}
            {reviewing && !anyBusy && rows.length === 0 && <p className={styles.hint}>읽은 반응이 없습니다.</p>}

            {(reviewing || confirmedAll) && rows.length > 0 && (
              <>
                <div className={styles.tabs} role="group" aria-label="카드 선택">
                  {tabs.map(({ n, label }) => (
                    <button
                      key={n}
                      aria-pressed={tab === n}
                      className={`${styles.tab} ${tab === n ? styles.on : ""} ${n === UNKNOWN ? styles.unknown : statusOf(n)}`}
                      onClick={() => setTab(n)}
                    >
                      {needsCheck(n) && (
                        <span className={styles.mark} aria-hidden="true">
                          !{" "}
                        </span>
                      )}
                      {label}
                      {count(n) > 0 && <span className={styles.cnt}>{count(n)}</span>}
                      {needsCheck(n) && <span className="sr-only">, 확인 필요</span>}
                    </button>
                  ))}
                </div>
                <p className={styles.legend}>
                  <span className={styles.dotOk} /> 확인할 것 없음 <span className={styles.dotWarn} /> <b>!</b> 확인 필요
                </p>
                <p className={styles.hint}>
                  여러 {noun}과 카드에서 읽은 반응이 카드별로 합쳐져 있습니다. 숫자는 그 카드에서 읽은 반응 수입니다.
                  {hasUnknown && " '카드 미확인'의 반응은 삭제하거나 다시 올려야 저장할 수 있습니다."}
                </p>

                {shown.length === 0 && <p className={styles.hint}>이 카드에서 읽은 반응이 없습니다.</p>}
                <ol className={styles.rows}>
                  {shown.map((r, i) => (
                    <li key={r.key} className={r.needsReview && !r.locked ? styles.review : ""}>
                      <div className={styles.rowHead}>
                        <b>{i + 1}</b>
                        {items.length > 1 && <span className={styles.memo}>{r.photo}번 {noun}</span>}
                        {r.needsReview && !r.locked ? (
                          <span className={styles.flag}>확인 필요{r.note ? ` · ${r.note}` : ""}</span>
                        ) : (
                          r.note && <span className={styles.memo}>메모 · {r.note}</span>
                        )}
                        <span className="sp" />
                        {r.needsReview && editable && !r.locked && (
                          <button
                            className="btn sm"
                            onClick={() => {
                              focusRow(r.key); // 누른 버튼이 없어지므로 그 행의 반응 칸으로 옮긴다
                              editRow(r.itemId, r.key, { needsReview: false });
                            }}
                            aria-label={`${i + 1}번 반응 확인했음`}
                          >
                            확인했음
                          </button>
                        )}
                        {editable && !r.locked && (
                          <button className="btn sm danger" onClick={() => removeRow(r.itemId, r.key)} aria-label={`${i + 1}번 반응 삭제`}>
                            삭제
                          </button>
                        )}
                      </div>
                      <label className={styles.field}>
                        <span>반응</span>
                        <input
                          id={`ocr-${r.key}`}
                          className={styles.input}
                          aria-label={`${i + 1}번 반응`}
                          value={r.responseText}
                          aria-invalid={isTooLong(r)}
                          disabled={!editable || r.locked}
                          onChange={(e) => editRow(r.itemId, r.key, { responseText: e.target.value })}
                        />
                      </label>
                      <label className={styles.field}>
                        <span>질문 단계</span>
                        <input
                          className={styles.input}
                          aria-label={`${i + 1}번 질문 단계`}
                          value={r.inquiryText}
                          disabled={!editable || r.locked}
                          onChange={(e) => editRow(r.itemId, r.key, { inquiryText: e.target.value })}
                        />
                      </label>
                    </li>
                  ))}
                </ol>

                {editable && (
                  <div className={styles.actions}>
                    <button ref={addRowRef} className="btn sm" onClick={addRow}>
                      + 이 카드에 행 추가
                    </button>
                    <span className="sp" />
                    {reviewLeft > 0 && <span className={styles.hint}>확인 필요 {reviewLeft}개</span>}
                    <button ref={saveRef} className="btn pri" disabled={!canSave} onClick={save}>
                      {saving ? "저장 중…" : `기록에 추가 (${filled.length}개)`}
                    </button>
                  </div>
                )}
                {editable && (
                  <p className={styles.hint}>
                    {noun} 속 영역 표시(타원, W)는 읽지 않습니다. 반응 글과 질문 단계만 추가되며, 카드 위 영역은 기록 화면에서 직접 표시해 주세요.
                  </p>
                )}
                {editable && unassigned.length > 0 && (
                  <p className={styles.err}>
                    카드를 알 수 없는 반응이 {unassigned.length}개 있습니다. 해당 카드 탭에서 &quot;+ 이 카드에 행 추가&quot;로 옮겨 적은 뒤 &quot;카드 미확인&quot; 탭에서
                    삭제해 주세요.
                  </p>
                )}
                {tooLong && <p className={styles.err}>반응은 200자까지 입력할 수 있습니다. 200자를 넘은 곳: {longRows.join(", ")}</p>}
                {editable && notStarted && (
                  <p className={styles.err}>아직 분석하지 않은 {noun}이 있습니다. &quot;{analyzeLabel}&quot;을 누르거나 그 {noun}을 삭제해야 기록에 추가할 수 있습니다.</p>
                )}
                {editable && reviewLeft > 0 && <p className={styles.hint}>&apos;확인 필요&apos; 표시가 있는 행은 AI가 확신하지 못한 곳입니다. {noun}과 비교해 고친 뒤 &quot;확인했음&quot;을 눌러 주세요.</p>}
                {added && (
                  <div className={styles.ok}>
                    {added.cards.map((n) => CARDS[n - 1]).join(", ")}번 카드에 반응 {added.n}개를 추가했습니다. <Link ref={recordLinkRef} href={`/exams/${id}/record`}>
                      기록 화면에서 영역 표시하기
                    </Link>
                  </div>
                )}
              </>
            )}
          </section>
        </div>
      </main>
    </>
  );
}
