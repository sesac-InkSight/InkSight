import { act, createElement, useState } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import CodingSection from "./CodingSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const row = (id, no) => ({ id, card: "I", no, response: "박쥐", inquiry: "", marks: [], coding: { code: "Wo", confirmed: false } });
const confirmed = new Set();
const answer = () => ({ id: 1, state: "ENCODING", responses: [row("r1", 1), row("r2", 2)].map((r) => ({ ...r, coding: { ...r.coding, confirmed: confirmed.has(r.id) } })) });

vi.mock("@/lib/api", async (original) => ({
  ...(await original()),
  api: { aiLimit: async () => null, analysisStatus: async () => ({ status: "NONE" }), updateCode: async (_, rid) => (confirmed.add(rid), answer()) },
}));

function Page() {
  const [doc, setDoc] = useState(answer);
  const [busy, setBusy] = useState(false);
  const run = async (fn) => {
    setBusy(true);
    await fn();
    setBusy(false);
  };
  return createElement(CodingSection, { doc, setDoc, busy, run });
}

it("부호를 수락하면 다음 미확정 칸으로, 마지막이면 [부호 확정]으로 포커스를 옮긴다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(Page)));
  const input = (no) => host.querySelector(`input[aria-label="반응 ${no} 부호"]`);
  const enter = (repeat) => act(async () => document.activeElement.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", repeat, bubbles: true })));

  input(1).focus();
  await enter(false);
  expect(document.activeElement).toBe(input(2));

  await enter(true); // Enter를 누르고 있어서 반복된 입력으로는 확정하지 않는다
  expect(input(2)).not.toBeNull();

  await enter(false);
  expect(document.activeElement.textContent).toBe("부호 확정");
  act(() => root.unmount());
});
