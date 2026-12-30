package com.inksight.usage;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 열려 있는 [AI 사용량] 화면에 "바뀌었다"만 알린다(SSE). 값은 화면이 다시 조회한다.
 * shortcut: 서버가 한 대일 때만 맞다. 여러 대면 다른 서버에서 끝난 분석은 알리지 못한다.
 */
@Component
public class UsageStream {
    /** 이만큼 지나면 끊는다. 화면이 스스로 다시 연결하고, 로그인이 풀렸으면 거기서 멈춘다 */
    private static final long TIMEOUT_MS = 60 * 60 * 1000L;

    private final Set<SseEmitter> open = ConcurrentHashMap.newKeySet();

    SseEmitter connect() {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        emitter.onCompletion(() -> open.remove(emitter));
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> open.remove(emitter));
        open.add(emitter);
        send(emitter); // 연결되자마자 한 번 보내, 끊긴 사이에 바뀐 것을 화면이 다시 조회하게 한다
        return emitter;
    }

    void changed() {
        open.forEach(this::send);
    }

    private void send(SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event().data("changed"));
        } catch (IOException | IllegalStateException gone) {
            open.remove(emitter); // 화면을 닫았다
        }
    }

    /** 열린 연결이 남아 있으면 서버가 꺼질 때 끝나기를 기다린다 */
    @EventListener(ContextClosedEvent.class)
    void close() {
        open.forEach(SseEmitter::complete);
    }
}
