import Link from "next/link";
import styles from "./LegalPage.module.css";

// 이용약관, 개인정보 처리방침의 공통 틀
export default function LegalPage({ title, children }) {
  return (
    <main id="main" className={`wrap ${styles.doc}`}>
      <p>
        <Link href="/">처음 화면</Link>
      </p>
      <h1>{title}</h1>
      <p className={styles.draft}>
        <strong>초안입니다.</strong> 법률 검토를 받기 전이며, [대괄호]로 표시한 곳은 운영하는 기관이 채워야 합니다.
      </p>
      <p>시행일: [시행일]</p>
      {children}
    </main>
  );
}
