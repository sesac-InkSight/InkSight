import { useEffect } from "react";

// 저장하지 않은 내용이 있을 때(active) 화면을 떠나려 하면 경고한다.
// 새로고침·탭 닫기는 브라우저 기본 경고, 같은 탭에서 다른 화면으로 가는 링크는 확인 창으로 막는다.
// 새 탭 열기·다운로드·같은 주소·allowPath로 가는 링크는 막지 않는다. 뒤로 가기는 guardBack일 때만 막는다.
export function useLeaveWarning(active, message, allowPath, guardBack = false) {
  useBackWarning(active && guardBack, message);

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

// 브라우저는 뒤로 가기를 취소할 수 없어서, 같은 주소의 방문 기록을 하나 더 쌓아 두고 그 칸이 빠질 때 묻는다.
// 뒤로 가기를 여러 칸 한 번에 건너뛰면(버튼을 길게 눌러 고르기) 주소가 바로 바뀌므로 묻지 않는다.
function useBackWarning(active, message) {
  useEffect(() => {
    if (!active) return;
    const path = window.location.pathname;
    // Next가 쓰는 history.state를 그대로 두어야 라우터가 같은 화면으로 알아본다
    const push = () => window.history.pushState({ ...window.history.state, leaveGuard: true }, "", window.location.href);
    if (!window.history.state?.leaveGuard) push();

    const onPop = () => {
      if (window.location.pathname !== path || window.history.state?.leaveGuard) return;
      if (window.confirm(message)) {
        window.removeEventListener("popstate", onPop);
        window.history.back();
      } else push();
    };
    window.addEventListener("popstate", onPop);
    return () => window.removeEventListener("popstate", onPop);
  }, [active, message]);
}
