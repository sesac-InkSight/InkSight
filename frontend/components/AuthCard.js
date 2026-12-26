import Link from "next/link";
import Logo from "./Logo";
import styles from "./AuthCard.module.css";

// 로그인·회원가입·비밀번호 찾기·비밀번호 변경 화면의 공통 틀. 가운데 흰 카드 하나.
export default function AuthCard({ title, subtitle, children, footer }) {
  return (
    <main id="main" className={styles.page}>
      <div className={styles.card}>
        <Link href="/" className={styles.logo} aria-label="InkSight 처음 화면">
          <Logo />
        </Link>
        <h1 className={styles.title}>{title}</h1>
        {subtitle && <p className={styles.subtitle}>{subtitle}</p>}
        {children}
      </div>
      {footer && <div className={styles.footer}>{footer}</div>}
    </main>
  );
}

// 입력 칸 하나: 이름표, 입력, 아래 도움말 또는 오류
// 추천 목록이 뜨는 입력칸은 htmlFor를 준다. label로 감싸면 추천 글자까지 칸 이름으로 읽힌다
export function AuthField({ label, hint, error, htmlFor, children }) {
  const Box = htmlFor ? "div" : "label";
  const Name = htmlFor ? "label" : "span";
  return (
    <Box className={styles.field}>
      <Name className={styles.label} htmlFor={htmlFor}>
        {label}
      </Name>
      {children}
      {error ? <span className={styles.fieldError}>{error}</span> : hint && <span className={styles.hint}>{hint}</span>}
    </Box>
  );
}

// 제출이 막혔을 때 첫 번째 잘못된 칸으로 초점을 옮겨, 스크린 리더가 칸 이름과 오류를 읽게 한다.
// 이미 그 칸에 있으면 다시 읽지 않으므로 한 번 뺐다가 넣는다
export function focusInvalid(form) {
  const input = form.querySelector('[aria-invalid="true"]');
  input?.blur();
  input?.focus();
}

export { styles as authStyles };
