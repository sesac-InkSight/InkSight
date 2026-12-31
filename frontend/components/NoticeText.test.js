import { renderToStaticMarkup } from "react-dom/server";
import { createElement } from "react";
import { expect, it } from "vitest";
import NoticeText from "./NoticeText";

const html = (text) => renderToStaticMarkup(createElement(NoticeText, { text }));

it("굵은 글씨와 사이트에 넣어 둔 그림을 보여 준다", () => {
  const out = html("**꼭** 읽어 주세요\n\n![가입 화면](/guide/01-signup.png)\n\n다음 줄");
  expect(out).toContain("<b>꼭</b> 읽어 주세요");
  expect(out).toContain('src="/guide/01-signup.png"');
  expect(out).toContain('alt="가입 화면"');
  expect(out).toContain("<p>다음 줄</p>");
});

it("다른 주소의 그림과 HTML은 글자 그대로 보여 준다", () => {
  const out = html("![x](https://example.com/a.png)\n![x](/guide/../a.png)\n<script>alert(1)</script>");
  expect(out).not.toContain("<img");
  expect(out).not.toContain("<script>");
});

it("줄바꿈만 있는 예전 공지는 그대로 보여 준다", () => {
  expect(html("첫 줄\n둘째 줄")).toBe("<p>첫 줄\n둘째 줄</p>");
});
