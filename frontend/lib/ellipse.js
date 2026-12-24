// 카드 그림 위에 타원을 그리는 계산. 좌표는 그림 크기 기준 0~1 값이다(CardCanvas가 쓴다).

// 너무 작은 동그라미는 실수로 누른 것으로 본다(그림 크기의 1.5%)
export const MIN_RADIUS = 0.015;

// 화면 좌표(clientX/Y)를 그림 안 0~1 좌표로. 그림 밖은 가장자리로 모은다. 크기가 0인 그림(이미지 실패)은 null
export function toPoint(clientX, clientY, rect) {
  if (!rect.width || !rect.height) return null;
  const clamp = (v) => Math.min(1, Math.max(0, v));
  return { x: clamp((clientX - rect.left) / rect.width), y: clamp((clientY - rect.top) / rect.height) };
}

// 드래그 시작점과 끝점을 두 점을 지나는 사각형에 꼭 맞는 타원으로. 어느 방향으로 끌어도 같다
export const toEllipse = (a, b) => ({
  center_x: (a.x + b.x) / 2,
  center_y: (a.y + b.y) / 2,
  radius_x: Math.abs(b.x - a.x) / 2,
  radius_y: Math.abs(b.y - a.y) / 2,
});

// 가로·세로 둘 다 문턱을 넘어야 기록한다(가로로만 길게 끈 선은 버린다)
export const isBigEnough = (e) => e.radius_x > MIN_RADIUS && e.radius_y > MIN_RADIUS;
