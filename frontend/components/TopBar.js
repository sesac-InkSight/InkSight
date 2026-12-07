import Link from "next/link";
import Logo from "./Logo";
import styles from "./TopBar.module.css";

// 상단 막대. 왼쪽에 InkSight 로고.
export default function TopBar({ client, children, showListLink = true }) {
  return (
    <header className={styles.top}>
      <Link href="/" className={styles.logo} aria-label="InkSight 처음 화면">
        <Logo />
      </Link>
      {client && (
        <span>
          내담자 <b>{client}</b>
        </span>
      )}
      <span className="sp" />
      {children}
      {showListLink && (
        <Link href="/" className="btn sm">
          내담자 리스트
        </Link>
      )}
      <nav className={styles.links}>
        <Link href="/notices">공지사항</Link>
        <Link href="/inquiries/new">문의하기</Link>
        <Link href="/admin">관리자</Link>
      </nav>
    </header>
  );
}
