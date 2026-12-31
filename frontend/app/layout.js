import localFont from "next/font/local";
import Link from "next/link";
import "./globals.css";
import LegalLink from "@/components/LegalLink";
import { ToastProvider } from "@/components/Toast";
import AuthGate from "@/components/AuthGate";
import EnvWarning from "@/components/EnvWarning";
import InquiryWidget from "@/components/InquiryWidget";

// 글꼴 파일을 빌드 때 함께 묶어 미리 내려받게 한다. 글꼴이 바뀔 때 글자가 출렁이는 것도 줄인다
const pretendard = localFont({
  src: "../public/fonts/Pretendard.woff2",
  weight: "45 920", // 가변 글꼴이라 굵기를 한 파일로 다 쓴다
  display: "swap",
  variable: "--font-pretendard",
});

// 부호·점수처럼 자리를 맞춰 보여 줄 값에 쓰는 고정폭 글꼴
const sfMono = localFont({
  src: "../public/fonts/SFMono.otf",
  weight: "400",
  display: "swap",
  variable: "--font-sfmono",
});

export const metadata = {
  // 화면마다 title을 주면 "화면 이름 · InkSight"가 된다. 처음 화면은 default를 쓴다
  title: { default: "InkSight · 로르샤흐 검사 결과지 작성", template: "%s · InkSight" },
  description: "로르샤흐 검사 기록, 부호화 검토, 구조적 요약, 보고서 초안 작성",
  // 포털 검색에 나오지 않게 한다. 서버(nginx)도 X-Robots-Tag 헤더를 붙이지만, 네이버는 이 메타 태그로 안내한다
  robots: { index: false, follow: false },
};

// 화면을 열 때마다 만들어야 스크립트에 그때의 번호(nonce)가 붙는다(middleware.js). 미리 만들어 두면 번호가 없어 스크립트가 막힌다
export const dynamic = "force-dynamic";

export default function RootLayout({ children }) {
  return (
    <html lang="ko" className={`${pretendard.variable} ${sfMono.variable}`}>
      <body>
        <a href="#main" className="skip">
          본문으로 건너뛰기
        </a>
        <ToastProvider>
          <AuthGate>{children}</AuthGate>
          <InquiryWidget />
          <footer className="site-footer">
            <LegalLink doc="terms">이용약관</LegalLink> ·{" "}
            <LegalLink doc="privacy">
              <strong>개인정보 처리방침</strong>
            </LegalLink>{" "}
            · <Link href="/notices">공지사항</Link>
            <div>비영리 파일럿 서비스(2027년 1월 14일까지) · AI 결과는 참고 자료이며 진단이 아닙니다.</div>
            <div>© 2026 InkSight 프로젝트 팀</div>
          </footer>
          <EnvWarning />
        </ToastProvider>
      </body>
    </html>
  );
}
