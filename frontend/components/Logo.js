import styles from "./Logo.module.css";

// InkSight 로고: 둥근 사각 타일 안에 좌우 대칭 잉크 얼룩(로르샤흐). 위쪽 날개의 빈 점은 '보는 눈(Sight)'.
// 같은 그림을 app/icon.svg(파비콘)로도 쓴다.
const HALF =
  "M15.3 8.6C13.2 6.1 9.6 5.2 6.9 6.6C4.5 7.9 4.6 11.4 6.5 13.3C8 14.8 10.7 15.2 12.5 15.8C13.7 16.2 14.7 16.8 15.3 17.5ZM11.2 10.3a1.5 1.5 0 1 0 -3 0a1.5 1.5 0 1 0 3 0ZM15.3 18.5C13.9 17.9 11.4 17.9 9.6 19.1C7.8 20.3 8 23.1 9.8 24.3C11.6 25.5 14.1 24.9 15.3 23.1Z";

export function LogoMark({ size = 26 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 32 32" aria-hidden="true" className={styles.mark}>
      <defs>
        <linearGradient id="inksight-tile" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="#6366f1" />
          <stop offset="1" stopColor="#3b0764" />
        </linearGradient>
      </defs>
      <rect width="32" height="32" rx="7" fill="url(#inksight-tile)" />
      <g fill="#fff" fillRule="evenodd">
        <path d={HALF} />
        <path d={HALF} transform="translate(32 0) scale(-1 1)" />
      </g>
    </svg>
  );
}

export default function Logo() {
  return (
    <span className={styles.logo}>
      <LogoMark />
      <span className={styles.word}>
        Ink<b>Sight</b>
      </span>
    </span>
  );
}
