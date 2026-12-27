// 브라우저 알림. 지원하지 않거나 허용하지 않았으면 아무 일도 하지 않는다.

// 허용 여부는 사용자가 버튼을 누른 순간에만 물을 수 있다(브라우저 규칙). 한 번 거절하면 다시 묻지 않는다.
export function askNotifyPermission() {
  if (typeof Notification !== "undefined" && Notification.permission === "default") {
    Notification.requestPermission().catch(() => {});
  }
}

// 지금 이 탭을 보고 있으면 알림이 필요 없으니 보내지 않는다. 알림을 누르면 이 탭으로 돌아온다.
export function notify(title, body) {
  if (typeof Notification === "undefined" || Notification.permission !== "granted") return;
  if (document.visibilityState === "visible" && document.hasFocus()) return;
  try {
    const n = new Notification(title, { body, icon: "/icon.svg", tag: title }); // 같은 종류의 알림은 하나만 남는다
    n.onclick = () => {
      window.focus();
      n.close();
    };
  } catch {
    // 안드로이드 크롬처럼 new Notification을 못 쓰는 브라우저. 알림 때문에 부른 쪽의 일이 실패하면 안 된다
  }
}
