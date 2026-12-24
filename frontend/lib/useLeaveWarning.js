import { useEffect } from "react";

// 저장하지 않은 내용이 있을 때(active) 화면을 떠나려 하면 경고한다.
// 새로고침·탭 닫기는 브라우저 기본 경고, 같은 탭에서 다른 화면으로 가는 링크는 확인 창으로 막는다.
// 새 탭 열기·다운로드·같은 주소·allowPath로 가는 링크는 막지 않는다. (브라우저 뒤로 가기는 막지 못한다)
export function useLeaveWarning(active, message, allowPath) {
  useEffect(() => {
    if (!active) return;

    const warnUnload = (e) => {
      e.preventDefault();
      e.returnValue = "";
    };

    const warnLink = (e) => {
      if (e.defaultPrevented || e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
      const link = e.target instanceof Element ? e.target.closest("a[href]") : null;
      if (!link || link.hasAttribute("download")) return;
      const target = link.getAttribute("target")?.toLowerCase();
      if (target && !["_self", "_top", "_parent"].includes(target)) return;

      const to = new URL(link.href, window.location.href);
      const here = new URL(window.location.href);
      if (!["http:", "https:"].includes(to.protocol)) return;
      if (to.origin !== here.origin) return; // 외부 사이트는 beforeunload 경고에 맡긴다
      if (to.pathname === here.pathname && to.search === here.search) return;
      if (to.pathname === allowPath) return;

      if (!window.confirm(message)) {
        e.preventDefault();
        e.stopPropagation();
      }
    };

    window.addEventListener("beforeunload", warnUnload);
    document.addEventListener("click", warnLink, true);
    return () => {
      window.removeEventListener("beforeunload", warnUnload);
      document.removeEventListener("click", warnLink, true);
    };
  }, [active, message, allowPath]);
}
