// @vitest-environment node
import { describe, expect, it } from "vitest";
import { contentSecurityPolicy } from "@/lib/csp";
import { config, middleware } from "@/middleware";

const directive = (csp, name) => csp.split("; ").find((d) => d.startsWith(`${name} `));

describe("contentSecurityPolicy", () => {
  it("번호가 붙은 스크립트만 허용한다", () => {
    const script = directive(contentSecurityPolicy("abc", { dev: false }), "script-src");
    expect(script).toContain("'nonce-abc'");
    expect(script).not.toContain("unsafe");
  });

  it("백엔드 주소로 요청하고 그림을 받을 수 있다", () => {
    const csp = contentSecurityPolicy("abc", { api: "https://api.example.com/base" });
    expect(directive(csp, "connect-src")).toBe("connect-src 'self' https://api.example.com");
    expect(directive(csp, "img-src")).toContain("https://api.example.com");
  });
});

describe("middleware", () => {
  const open = () => middleware(new Request("http://localhost:3000/login")).headers.get("Content-Security-Policy");

  it("화면을 열 때마다 번호가 바뀐다", () => {
    expect(open()).toMatch(/'nonce-[A-Za-z0-9+/=]{20,}'/);
    expect(open()).not.toBe(open());
  });

  it("화면에는 적용하고 파일은 건너뛴다", () => {
    const path = new RegExp(`^${config.matcher[0]}$`);
    for (const p of ["/", "/login", "/exams/1/record", "/admin/ai"]) expect(path.test(p)).toBe(true);
    for (const p of ["/_next/static/a.js", "/guide/01-signup.png", "/icon.svg"]) expect(path.test(p)).toBe(false);
  });
});
