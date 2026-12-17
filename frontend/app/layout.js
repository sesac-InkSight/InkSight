import "./globals.css";
import { ToastProvider } from "@/components/Toast";
import AuthGate from "@/components/AuthGate";
import InquiryWidget from "@/components/InquiryWidget";

export const metadata = {
  title: "InkSight · 로르샤흐 검사 결과지 작성",
  description: "로르샤흐 검사 기록, 부호화 검토, 구조적 요약, 보고서 초안 작성",
};

export default function RootLayout({ children }) {
  return (
    <html lang="ko">
      <body>
        <ToastProvider>
          <AuthGate>{children}</AuthGate>
          <InquiryWidget />
        </ToastProvider>
      </body>
    </html>
  );
}
