"use client";

import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { api } from "@/lib/api";

// 로그인하지 않아도 볼 수 있는 화면: 공지사항, 로그인·가입·재설정 화면, 오류 화면
const PUBLIC = /^\/(notices|login|signup|forgot-password|reset-password|admin\/login|admin\/signup|error)(\/|$)/;

// 나머지 화면은 임상심리사나 관리자로 로그인해야 들어갈 수 있다. 아니면 로그인 화면으로 보낸다.
// 화면을 숨기는 것일 뿐이라 데이터 보호는 서버(SecurityConfig)가 따로 한다.
export default function AuthGate({ children }) {
  const pathname = usePathname();
  const router = useRouter();
  const open = PUBLIC.test(pathname);
  const [allowed, setAllowed] = useState(false);

  useEffect(() => {
    if (open) return;
    let alive = true;
    setAllowed(false);
    Promise.allSettled([api.accountMe(), api.me()]).then((r) => {
      if (!alive) return;
      const known = r.filter((x) => x.status === "fulfilled");
      const loggedIn = known.some((x) => x.value.loggedIn);
      // 서버에 닿지 못해 둘 다 모르면 보내지 않는다(각 화면이 연결 오류를 알린다)
      if (loggedIn || known.length === 0) setAllowed(true);
      // 처음 주소(/)로 들어온 비로그인 방문자에게는 공지사항을 첫 화면으로 보여 준다
      else router.replace(pathname === "/" ? "/notices" : pathname.startsWith("/admin") ? "/admin/login" : "/login");
    });
    return () => {
      alive = false;
    };
  }, [pathname, open, router]);

  return open || allowed ? children : null;
}
