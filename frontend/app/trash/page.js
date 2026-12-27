"use client";

import { useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";

export default function TrashPage() {
  const toast = useToast();
  const [items, setItems] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  const load = () =>
    api
      .listTrash()
      .then((list) => {
        setItems(list);
        setError("");
      })
      .catch((e) => setError(e.message));
  useEffect(() => {
    load();
  }, []);

  const run = async (work, done) => {
    setBusy(true);
    try {
      await work();
      toast(done);
    } catch (e) {
      toast(e.message, "error");
    }
    await load();
    setBusy(false);
  };

  const purge = (item) => {
    if (!window.confirm(`${item.clientCode} (${item.examDate}) 검사를 완전히 지울까요? 되살릴 수 없습니다.`)) return;
    run(() => api.purgeExam(item.id), "완전히 지웠습니다.");
  };

  return (
    <>
      <TopBar />
      <main id="main" className="wrap">
        <h1>휴지통</h1>
        <p>지운 검사는 30일 동안 여기에 있다가 자동으로 완전히 지워집니다. 사진 읽기에 올린 사진은 바로 지워져 되살릴 수 없습니다.</p>
        {error && (
          <div className="error" role="alert">
            {error}
          </div>
        )}
        <div className="sec">
          <table>
            <thead>
              <tr>
                <th>내담자 코드</th>
                <th>이름</th>
                <th>검사일</th>
                <th>지워지는 날</th>
                <th>
                  <span className="sr-only">작업</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {items?.map((item) => (
                <tr key={item.id}>
                  <td>{item.clientCode}</td>
                  <td>{item.clientName || "-"}</td>
                  <td>{item.examDate}</td>
                  <td>{item.purgeAt}</td>
                  <td style={{ textAlign: "right" }}>
                    <button
                      className="btn sm pri"
                      disabled={busy}
                      aria-label={`되살리기, ${item.clientCode}`}
                      onClick={() => run(() => api.restoreExam(item.id), "되살렸습니다.")}
                    >
                      되살리기
                    </button>{" "}
                    <button className="btn sm danger" disabled={busy} aria-label={`영구 삭제, ${item.clientCode}`} onClick={() => purge(item)}>
                      영구 삭제
                    </button>
                  </td>
                </tr>
              ))}
              {items && items.length === 0 && (
                <tr>
                  <td colSpan={5}>휴지통이 비어 있습니다.</td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </main>
    </>
  );
}
