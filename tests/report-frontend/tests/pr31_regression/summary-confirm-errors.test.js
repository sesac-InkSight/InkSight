// PR #31 추가 수정 격리 화면 시험: [점수 확정] 실패(409·502·503) 때 결과지 분석 화면이 무엇을 보여 주는지.
// 실제 백엔드 대신 fetch를 가로채고, 오류 본문은 격리 e2e에서 실제 Spring이 돌려준 본문(captured_errors.json)을 쓴다.
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { render, screen, fireEvent, waitFor, cleanup } from "@testing-library/react";
import fs from "node:fs";
import path from "node:path";

vi.mock("next/navigation", () => ({ usePathname: () => "/exams/7/analysis", useParams: () => ({ id: "7" }), useRouter: () => ({ push() {}, replace() {} }) }));

const { ToastProvider } = await import("@/components/Toast");
const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page");

const CAPTURED = JSON.parse(fs.readFileSync(path.resolve(__dirname, "../../e2e/captured_errors.json"), "utf-8"));
const SECRETS = ["e2e-internal-TOKEN-6b1f", "sk-e2e-fake-KEY", "SUMMARYMARK-e2e-7c2d", "AI_SERVER_TOKEN", "Exception"];

function summaryDoc() {
  return {
    id: 7, clientCode: "SYN-0001", examDate: "2026-12-01", state: "SUMMARY", responses: [],
    summary: { values: { R: 14, L: "0.56", EB: "3:2.5" }, overrides: {}, notes: [], confirmed: false },
    report: null,
  };
}

function mockFetch(confirmStatus, confirmBody) {
  const calls = [];
  globalThis.fetch = vi.fn(async (url, init = {}) => {
    const method = init.method || "GET";
    calls.push(`${method} ${url}`);
    if (method === "POST" && String(url).endsWith("/api/exams/7/summary/confirm")) {
      return new Response(confirmBody === undefined ? "" : JSON.stringify(confirmBody), {
        status: confirmStatus, headers: { "Content-Type": "application/json" },
      });
    }
    return new Response(JSON.stringify(summaryDoc()), { status: 200, headers: { "Content-Type": "application/json" } });
  });
  return calls;
}

async function clickConfirm() {
  render(<ToastProvider><AnalysisPage /></ToastProvider>);
  const btn = await screen.findByRole("button", { name: "점수 확정" });
  fireEvent.click(btn);
  return btn;
}

describe("[점수 확정] 실패 시 화면 안내(실제 Spring 오류 본문)", () => {
  beforeEach(() => {
    vi.spyOn(window, "scrollTo").mockImplementation(() => {});
    Element.prototype.scrollIntoView = () => {};
  });
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  const cases = [
    ["409_duplicate", 409],
    ["409_state", 409],
    ["502_llm_failed", 502],
    ["503_quota", 503],
    ["503_auth", 503],
    ["503_connect", 503],
  ];

  for (const [key, status] of cases) {
    it(`${key}: HTTP ${status} → 서버 문구를 오류 알림으로 보여 주고 단계는 그대로`, async () => {
      const body = CAPTURED[key];
      expect(body, `captured ${key}`).toBeTruthy();
      expect(body.status).toBe(status);
      const calls = mockFetch(status, body);
      const btn = await clickConfirm();

      const toast = await screen.findByRole("status");
      expect(toast.textContent).toBe(body.message);
      for (const s of SECRETS) expect(toast.textContent).not.toContain(s);
      expect(document.body.textContent).not.toContain("보고서 초안을 만들었습니다");
      // 실패 후에도 SUMMARY 화면(점수 확정 버튼 다시 누를 수 있음), 확정 요청은 1번
      await waitFor(() => expect(btn.disabled).toBe(false));
      expect(calls.filter((c) => c.startsWith("POST")).length).toBe(1);
    });
  }

  it("503_auth: 사용자에게는 관리자 문의만(토큰 설정 안내 없음)", async () => {
    mockFetch(503, CAPTURED["503_auth"]);
    await clickConfirm();
    const toast = await screen.findByRole("status");
    expect(toast.textContent).toBe("AI 서비스 연결에 문제가 발생했습니다. 관리자에게 문의해 주세요.");
    expect(CAPTURED["503_auth"].code).toBe("AI_SERVER_AUTH_FAILED");
  });

  it("503_quota: 한도 초과 안내, code=QUOTA_EXCEEDED", async () => {
    mockFetch(503, CAPTURED["503_quota"]);
    await clickConfirm();
    const toast = await screen.findByRole("status");
    expect(toast.textContent).toBe("AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요.");
    expect(CAPTURED["503_quota"].code).toBe("QUOTA_EXCEEDED");
  });

  it("본문 없는 503 → 기본 문구", async () => {
    mockFetch(503, undefined);
    await clickConfirm();
    const toast = await screen.findByRole("status");
    expect(toast.textContent).toBe("요청을 처리하지 못했습니다.");
  });
});
