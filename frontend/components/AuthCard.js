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
export function AuthField({ label, hint, error, children }) {
  return (
    <label className={styles.field}>
      <span className={styles.label}>{label}</span>
      {children}
      {error ? <span className={styles.fieldError}>{error}</span> : hint && <span className={styles.hint}>{hint}</span>}
    </label>
  );
}

export { styles as authStyles };
