// HTTP 응답 코드별 안내 문구. /error/<코드> 화면과 404 화면이 함께 쓴다.
// 이 서비스(백엔드·스프링 기본 응답)가 실제로 돌려주는 코드만 둔다. 그 밖의 코드는 statusPageOf의 기본 안내로 보여 준다.
// action: login(로그인으로) | admin(관리자 로그인으로) | retry(다시 시도) | 없으면 처음 화면과 이전 화면 버튼만
export const STATUS_PAGES = {
  400: { title: "요청이 올바르지 않습니다", message: "보낸 내용에 빠졌거나 잘못된 값이 있습니다. 입력한 내용을 확인하고 다시 시도해 주세요." },
  401: { title: "로그인이 필요합니다", message: "로그인하지 않았거나 로그인 시간이 지났습니다. 다시 로그인해 주세요.", action: "login" },
  403: { title: "접근 권한이 없습니다", message: "이 페이지를 볼 권한이 없습니다. 관리자 전용 화면이라면 관리자 계정으로 로그인해 주세요.", action: "admin" },
  404: { title: "페이지를 찾을 수 없습니다", message: "주소가 잘못되었거나, 페이지가 옮겨졌거나 삭제되었을 수 있습니다." },
  405: { title: "허용되지 않는 요청입니다", message: "이 주소에서는 해당 방식의 요청을 받지 않습니다. 화면의 버튼으로 다시 시도해 주세요." },
  409: { title: "요청이 현재 상태와 충돌합니다", message: "이미 같은 데이터가 있거나 다른 곳에서 먼저 바뀌었습니다. 화면을 새로 고쳐 최신 상태를 확인해 주세요.", action: "retry" },
  413: { title: "보낸 내용이 너무 큽니다", message: "올린 파일이나 내용이 서버가 받을 수 있는 크기를 넘었습니다. 사진은 10MB 이하로 줄여서 다시 올려 주세요." },
  415: { title: "지원하지 않는 파일 형식입니다", message: "서버가 이 형식의 내용을 받을 수 없습니다. 사진은 JPEG 또는 PNG로 올려 주세요." },
  429: { title: "요청이 너무 많습니다", message: "짧은 시간에 너무 많은 요청을 보냈습니다. 잠시 기다렸다가 다시 시도해 주세요.", action: "retry" },
  // 500번대: 서버 쪽 문제. 사용자가 할 수 있는 일(다시 시도, 기다리기)을 안내한다.
  500: { title: "서버에 문제가 생겼습니다", message: "서버 안에서 예상하지 못한 오류가 발생해 요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요. 계속되면 문의해 주세요.", action: "retry" },
  502: { title: "서버 연결이 올바르지 않습니다", message: "중간 서버가 뒤쪽 서버로부터 올바르지 않은 응답을 받았습니다. 잠시 후 다시 시도해 주세요.", action: "retry" },
  503: { title: "서비스를 잠시 이용할 수 없습니다", message: "서버 점검 중이거나 이용자가 몰려 일시적으로 요청을 처리하지 못하고 있습니다. 잠시 후 다시 시도해 주세요.", action: "retry" },
};

export const STATUS_CODES = Object.keys(STATUS_PAGES).map(Number);

// 목록에 없는 코드가 와도 화면이 깨지지 않도록 하는 기본 안내. 500번대는 서버 문제, 그 밖에는 일반 오류로 본다.
const FALLBACKS = {
  server: { title: "서버에 문제가 생겼습니다", message: "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요. 계속되면 문의해 주세요.", action: "retry" },
  client: { title: "요청을 처리하지 못했습니다", message: "요청에 문제가 있어 처리하지 못했습니다. 화면을 새로 고치거나 처음 화면에서 다시 시도해 주세요." },
  other: { title: "문제가 발생했습니다", message: "요청을 처리하는 중 문제가 생겼습니다. 잠시 후 다시 시도해 주세요." },
};

export function statusPageOf(code) {
  const n = Number(code);
  if (STATUS_PAGES[n]) return STATUS_PAGES[n];
  if (n >= 500 && n < 600) return FALLBACKS.server;
  if (n >= 400 && n < 500) return FALLBACKS.client;
  return FALLBACKS.other;
}
