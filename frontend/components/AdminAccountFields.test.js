import { describe, expect, it } from "vitest";
import { accountError } from "./AdminAccountFields";

const form = (over) => ({ loginId: "boss.one_-1", password: "Passw0rd", confirm: "Passw0rd", ...over });

describe("accountError", () => {
  it("규칙에 맞으면 빈 문자열", () => {
    expect(accountError(form())).toBe("");
  });

  it("아이디 규칙에 어긋나면 거절한다", () => {
    for (const loginId of ["", "abc", "a".repeat(46), "관리자계정", "has space", "me@example.com"]) {
      expect(accountError(form({ loginId }))).toContain("아이디");
    }
  });

  it("약하거나 너무 짧고 긴 비밀번호는 거절한다", () => {
    for (const password of ["11111111", "abcdefgh", "abc1234", `a1${"x".repeat(71)}`]) {
      expect(accountError(form({ password, confirm: password }))).toContain("비밀번호는");
    }
  });

  it("확인이 다르면 거절한다", () => {
    expect(accountError(form({ confirm: "Passw0rd!" }))).toContain("확인");
  });
});
