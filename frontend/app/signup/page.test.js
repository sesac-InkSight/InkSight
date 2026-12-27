import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import SignupPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const signup = vi.hoisted(() => vi.fn(async () => ({})));
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace() {} }) }));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));
vi.mock("@/components/HospitalInput", () => ({ default: () => null }));
vi.mock("@/lib/api", async (original) => ({ ...(await original()), api: { accountSignup: signup } }));

it("약관과 개인정보에 모두 동의해야 가입한다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(SignupPage)));
  const type = (input, value) =>
    act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
  const [password, confirm] = host.querySelectorAll('input[type="password"]');
  await type(host.querySelector('input[type="email"]'), "a@hospital.com");
  await type(password, "test1234");
  await type(confirm, "test1234");
  const submit = () => act(async () => host.querySelector("form button").click());

  await submit();
  expect(signup).not.toHaveBeenCalled();
  expect(host.textContent).toContain("이용약관에 동의해 주세요.");

  await act(async () => host.querySelector('label[for="agreeTerms"]').click());
  await act(async () => host.querySelector("#agreePrivacy").click());
  await submit();
  expect(signup).toHaveBeenCalledWith(expect.objectContaining({ agreeTerms: true, agreePrivacy: true }));
  act(() => root.unmount());
  host.remove();
});
