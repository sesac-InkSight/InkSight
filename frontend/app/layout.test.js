import { expect, it, vi } from "vitest";

vi.mock("next/font/local", () => ({ default: () => ({ variable: "" }) }));

it("모든 화면에 검색 제외 표시를 넣는다", async () => {
  const { metadata } = await import("./layout");
  expect(metadata.robots).toEqual({ index: false, follow: false });
});
