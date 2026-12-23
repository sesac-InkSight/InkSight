import { useEffect, useRef, useState } from "react";
import { createAutosave, initialAutosave } from "@/lib/autosave";

// 자동 저장 상태 전환(lib/autosave.js)을 화면에 붙인다. 돌려주는 값: [제어 객체, 상태]
export function useAutosave({ save, getItems, onFailure }) {
  const [state, setState] = useState(initialAutosave);
  const latest = useRef({ save, getItems, onFailure });
  latest.current = { save, getItems, onFailure };
  const ref = useRef(null);
  if (!ref.current) {
    ref.current = createAutosave({
      save: (items, version) => latest.current.save(items, version),
      getItems: () => latest.current.getItems(),
      onFailure: (e) => latest.current.onFailure?.(e),
      onState: setState,
    });
  }
  useEffect(() => {
    const autosave = ref.current;
    autosave.activate();
    return () => autosave.dispose();
  }, []);
  return [ref.current, state];
}
