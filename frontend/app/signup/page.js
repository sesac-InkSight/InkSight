"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { flushSync } from "react-dom";
import AuthCard, { AuthField, authStyles as s, focusInvalid } from "@/components/AuthCard";
import LegalLink from "@/components/LegalLink";
import HospitalInput from "@/components/HospitalInput";
import { useToast } from "@/components/Toast";
import { api, PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";

const EMAIL_RULE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

// 임상심리사 회원가입. 가입하면 바로 로그인되고 처음 화면으로 간다. 이메일 인증을 켠 서버면 메일을 확인하라고 알린다.
export default function SignupPage() {
  const router = useRouter();
  const toast = useToast();
  const [form, setForm] = useState({ email: "", password: "", confirm: "", work: "", agreeTerms: false, agreePrivacy: false });
  const [touched, setTouched] = useState({});
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [mailed, setMailed] = useState(false); // 인증 링크를 보냈다

  // 입력 칸·버튼·링크가 아닌 곳을 누르면 포커스와 경고 문구를 걷는다(라벨 빈 곳을 눌러도 입력 칸으로 포커스가 가지 않게).
  // mousedown을 막으면 안내 문구를 드래그해서 복사할 수 없으므로 막지 않는다. 대신 클릭이 입력 칸으로 가는 것만 막는다.
  useEffect(() => {
    // 동의 문구(data-check 라벨)는 눌러서 체크해야 하므로 입력 칸처럼 다룬다
    const CONTROLS = "input, button, a, select, textarea, label[data-check], [aria-modal]";
    const onDown = (e) => {
      if (e.target.closest(CONTROLS)) return;
      // 기본 동작(포커스 이동)이 끝난 뒤에 걷어야 blur로 막 뜬 경고 문구도 함께 걷힌다(가입하기를 누르면 다시 뜬다)
      setTimeout(() => {
        document.activeElement?.blur();
        setTouched({});
      }, 0);
    };
    const onClick = (e) => {
      if (e.target.closest(CONTROLS)) return;
      if (e.target.closest("label")) e.preventDefault(); // 라벨 클릭이 입력 칸에 포커스를 주지 않게
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("click", onClick);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("click", onClick);
    };
  }, []);

  const email = form.email.trim();
  const problems = {
    email: !EMAIL_RULE.test(email)
      ? "올바른 이메일 주소를 입력해 주세요."
      : email.length > 255
        ? "이메일은 255자 이하로 입력해 주세요."
        : "",
    password: PASSWORD_RULE.test(form.password) ? "" : `비밀번호는 ${PASSWORD_HINT}로 입력해 주세요.`,
    confirm: form.confirm === form.password ? "" : "비밀번호가 서로 다릅니다.",
    agreeTerms: form.agreeTerms ? "" : "이용약관에 동의해 주세요.",
    agreePrivacy: form.agreePrivacy ? "" : "개인정보 수집·이용에 동의해 주세요.",
  };
  const valid = Object.values(problems).every((p) => !p);
  const show = (k) => (touched[k] ? problems[k] : "");
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });
  const touch = (k) => () => setTouched((t) => ({ ...t, [k]: true }));

  const submit = async (e) => {
    e.preventDefault();
    // 오류 표시가 화면에 그려진 뒤에 초점을 옮긴다
    flushSync(() => setTouched({ email: true, password: true, confirm: true, agreeTerms: true, agreePrivacy: true }));
    if (!valid) return focusInvalid(e.target);
    setError("");
    setBusy(true);
    try {
      const { agreeTerms, agreePrivacy } = form;
      const me = await api.accountSignup({ email, password: form.password, work: form.work.trim(), agreeTerms, agreePrivacy });
      if (!me.loggedIn) return setMailed(true);
      toast("회원가입에 성공했습니다.");
      router.replace("/");
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  if (mailed) {
    return (
      <AuthCard
        title="메일함을 확인해 주세요"
        subtitle={`${email}로 인증 링크를 보냈습니다. 24시간 안에 링크를 눌러 로그인하면 가입이 끝납니다.`}
        footer={<Link href="/login">로그인</Link>}
      >
        <div className={s.form}>
          <div className={s.success} role="status">
            메일이 오지 않으면 스팸함을 확인해 주세요. 이미 가입한 이메일에는 보내지 않으니{" "}
            <Link href="/forgot-password">비밀번호 찾기</Link>를 해 주세요.
          </div>
        </div>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="회원가입"
      subtitle="InkSight를 쓰는 임상심리사 계정을 만듭니다. 비밀번호를 잊으면 이 이메일로 재설정 링크를 보내 드립니다."
      footer={
        <>
          이미 계정이 있나요?
          <Link href="/login">로그인</Link>
        </>
      }
    >
      <form className={s.form} onSubmit={submit} noValidate>
        {error && (
          <div className={s.error} role="alert">
            {error}
          </div>
        )}
        <AuthField label="이메일" error={show("email")} hint="로그인 아이디로 씁니다.">
          <input
            className={s.input}
            type="email"
            autoComplete="email"
            placeholder="name@hospital.com"
            autoFocus
            aria-invalid={!!show("email")}
            value={form.email}
            onChange={set("email")}
            onBlur={touch("email")}
          />
        </AuthField>
        <AuthField label="비밀번호" error={show("password")} hint={PASSWORD_HINT}>
          <input
            className={s.input}
            type="password"
            autoComplete="new-password"
            aria-invalid={!!show("password")}
            value={form.password}
            onChange={set("password")}
            onBlur={touch("password")}
          />
        </AuthField>
        <AuthField label="비밀번호 확인" error={show("confirm")}>
          <input
            className={s.input}
            type="password"
            autoComplete="new-password"
            aria-invalid={!!show("confirm")}
            value={form.confirm}
            onChange={set("confirm")}
            onBlur={touch("confirm")}
          />
        </AuthField>
        <AuthField
          htmlFor="work"
          label={
            <>
              소속 병원<small>(선택)</small>
            </>
          }
        >
          <HospitalInput
            id="work"
            className={s.input}
            placeholder="예: OO대학교병원 정신건강의학과"
            maxLength={100}
            value={form.work}
            onChange={(v) => setForm({ ...form, work: v })}
          />
        </AuthField>
        {[
          ["agreeTerms", "terms", "이용약관"],
          ["agreePrivacy", "privacy", "개인정보 수집·이용"],
        ].map(([key, doc, name]) => (
          <div key={key}>
            <input
              id={key}
              type="checkbox"
              checked={form[key]}
              aria-invalid={!!show(key)}
              onChange={(e) => setForm({ ...form, [key]: e.target.checked })}
            />{" "}
            <label htmlFor={key} data-check>
              (필수) {name}에 동의합니다
            </label>{" "}
            <LegalLink doc={doc}>{name} 보기</LegalLink>
            {show(key) && (
              <div role="alert" style={{ color: "var(--red)", fontSize: 12 }}>
                {show(key)}
              </div>
            )}
          </div>
        ))}
        <button className={s.submit} disabled={busy}>
          {busy ? "가입하는 중…" : "가입하기"}
        </button>
      </form>
    </AuthCard>
  );
}
