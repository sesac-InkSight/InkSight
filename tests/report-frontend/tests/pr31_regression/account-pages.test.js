// 최신 develop 계정 화면 회귀(격리 복사본): 비밀번호 찾기·재설정 링크 화면.
// 실제 백엔드 대신 fetch를 가로챈다. 원본 소스는 바꾸지 않고 복사본(app-copy)만 렌더링한다.
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { render, screen, fireEvent, waitFor, cleanup } from "@testing-library/react";

const replace = vi.fn();
vi.mock("next/navigation", () => ({ useParams: () => ({}), useRouter: () => ({ push() {}, replace }) }));

const { ToastProvider } = await import("@/components/Toast");
const { default: ForgotPage } = await import("@/app/forgot-password/page");
const { default: ResetPage } = await import("@/app/reset-password/page");
const { resetCsrf } = await import("@/lib/api");

const json = (status, body) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function mockFetch(handler) {
  const calls = [];
  globalThis.fetch = vi.fn(async (url, init = {}) => {
    const method = init.method || "GET";
    const u = String(url);
    calls.push({ method, url: u, headers: init.headers || {}, body: init.body ? JSON.parse(init.body) : undefined });
    if (u.endsWith("/api/auth/csrf")) return json(200, { headerName: "X-CSRF-TOKEN", token: "csrf-abc" });
    return handler(method, u, init);
  });
  return calls;
}

const page = (C) => render(<ToastProvider><C /></ToastProvider>);

beforeEach(() => {
  resetCsrf();
  replace.mockClear();
});
afterEach(() => {
  cleanup();
  window.history.replaceState(null, "", "/");
});

describe("비밀번호 찾기 화면", () => {
  it("이메일을 보내면 CSRF 토큰과 함께 요청하고 서버 문구를 보여 준다", async () => {
    const msg = "가입한 이메일이면 비밀번호 재설정 링크를 보냈습니다. 메일함(스팸함 포함)을 확인해 주세요.";
    const calls = mockFetch(() => json(200, { message: msg }));
    page(ForgotPage);
    fireEvent.change(screen.getByPlaceholderText("name@hospital.com"), { target: { value: "  a@b.test " } });
    fireEvent.click(screen.getByRole("button", { name: "재설정 링크 보내기" }));
    await screen.findByRole("status");
    await waitFor(() => expect(screen.getByRole("status").textContent).toBe(msg));
    const post = calls.find((c) => c.method === "POST");
    expect(post.url).toMatch(/\/api\/account\/password\/reset$/);
    expect(post.body).toEqual({ email: "a@b.test" });
    expect(post.headers["X-CSRF-TOKEN"]).toBe("csrf-abc");
    expect(screen.getByRole("button", { name: "다시 보내기" })).toBeTruthy();
  });

  it("1분 안 재요청(429)이면 서버 문구를 오류로 보여 준다", async () => {
    const msg = "잠시 후 다시 시도해 주세요. 메일은 1분에 한 번 보낼 수 있습니다.";
    mockFetch(() => json(429, { message: msg }));
    page(ForgotPage);
    fireEvent.change(screen.getByPlaceholderText("name@hospital.com"), { target: { value: "a@b.test" } });
    fireEvent.click(screen.getByRole("button", { name: "재설정 링크 보내기" }));
    await waitFor(() => expect(screen.getByRole("alert").textContent).toBe(msg));
  });

  it("이메일이 비어 있으면 버튼이 꺼져 있다", () => {
    mockFetch(() => json(200, {}));
    page(ForgotPage);
    expect(screen.getByRole("button", { name: "재설정 링크 보내기" }).disabled).toBe(true);
  });
});

describe("재설정 링크 화면", () => {
  it("토큰 없이 열면 링크 오류 안내", async () => {
    mockFetch(() => json(200, {}));
    page(ResetPage);
    expect(await screen.findByText("재설정 링크가 올바르지 않습니다")).toBeTruthy();
  });

  it("토큰은 주소창에서 지우고, 새 비밀번호 확인이 다르면 보내지 않는다", async () => {
    window.history.replaceState(null, "", "/reset-password?token=tok-123");
    const calls = mockFetch(() => json(200, { message: "ok" }));
    const { container } = page(ResetPage);
    await screen.findByText("새 비밀번호 정하기");
    expect(window.location.search).toBe("");
    const [pw, confirm] = container.querySelectorAll('input[type="password"]');
    fireEvent.change(pw, { target: { value: "newPass456" } });
    fireEvent.change(confirm, { target: { value: "newPass457" } });
    fireEvent.click(screen.getByRole("button", { name: "비밀번호 바꾸기" }));
    expect(await screen.findByText("새 비밀번호가 서로 다릅니다.")).toBeTruthy();
    expect(calls.filter((c) => c.method === "POST")).toHaveLength(0);
  });

  it("규칙에 안 맞는 비밀번호는 보내지 않는다", async () => {
    window.history.replaceState(null, "", "/reset-password?token=tok-123");
    const calls = mockFetch(() => json(200, { message: "ok" }));
    const { container } = page(ResetPage);
    await screen.findByText("새 비밀번호 정하기");
    const [pw, confirm] = container.querySelectorAll('input[type="password"]');
    fireEvent.change(pw, { target: { value: "short" } });
    fireEvent.change(confirm, { target: { value: "short" } });
    fireEvent.click(screen.getByRole("button", { name: "비밀번호 바꾸기" }));
    await waitFor(() => expect(container.textContent).toMatch(/새 비밀번호는 .*로 입력해 주세요\./));
    expect(calls.filter((c) => c.method === "POST")).toHaveLength(0);
  });

  it("성공하면 토큰·새 비밀번호를 보내고 로그인 화면으로 간다", async () => {
    window.history.replaceState(null, "", "/reset-password?token=tok-123");
    const msg = "비밀번호를 바꿨습니다. 새 비밀번호로 로그인해 주세요.";
    const calls = mockFetch(() => json(200, { message: msg }));
    const { container } = page(ResetPage);
    await screen.findByText("새 비밀번호 정하기");
    const [pw, confirm] = container.querySelectorAll('input[type="password"]');
    fireEvent.change(pw, { target: { value: "newPass456" } });
    fireEvent.change(confirm, { target: { value: "newPass456" } });
    fireEvent.click(screen.getByRole("button", { name: "비밀번호 바꾸기" }));
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/login"));
    const post = calls.find((c) => c.method === "POST");
    expect(post.url).toMatch(/\/api\/account\/password\/reset\/confirm$/);
    expect(post.body).toEqual({ token: "tok-123", newPassword: "newPass456" });
    expect(post.headers["X-CSRF-TOKEN"]).toBe("csrf-abc");
    expect(await screen.findByText(msg)).toBeTruthy();
  });

  it("만료·재사용 링크(400)면 서버 문구와 다시 찾기 링크", async () => {
    window.history.replaceState(null, "", "/reset-password?token=tok-used");
    const msg = "재설정 링크가 만료되었거나 올바르지 않습니다. 비밀번호 찾기를 다시 해 주세요.";
    mockFetch(() => json(400, { message: msg }));
    const { container } = page(ResetPage);
    await screen.findByText("새 비밀번호 정하기");
    const [pw, confirm] = container.querySelectorAll('input[type="password"]');
    fireEvent.change(pw, { target: { value: "newPass456" } });
    fireEvent.change(confirm, { target: { value: "newPass456" } });
    fireEvent.click(screen.getByRole("button", { name: "비밀번호 바꾸기" }));
    await waitFor(() => expect(screen.getByRole("alert").textContent).toContain(msg));
    expect(replace).not.toHaveBeenCalled();
  });
});
