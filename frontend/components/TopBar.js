import Link from "next/link";
import styles from "./TopBar.module.css";

// 상단 막대. 서비스명은 아직 정해지지 않아 화면 예시와 같이 "서비스명 미정"으로 둔다.
export default function TopBar({ client, children, showListLink = true }) {
  return (
    <header className={styles.top}>
      <Link href="/" className={styles.logo}>
        서비스명 미정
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
    </header>
  );
}
