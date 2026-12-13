package com.inchway.server.help;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.Crs;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/**
 * WebSocket 推送（规划 §7.1 WebSocket 协议）：消息形如 {@code {type, id, ts, payload}}，客户端按 id 去重。
 * 每个连接在握手时声明坐标系（默认 GCJ02），推送里的坐标按连接各自的坐标系给。
 * 目前是单实例，会话放在内存里；多实例部署时改用 Redis 发布订阅转发（§4.4）。
 */
@Component
public class HelpNotifier {

    static final String ATTR_USER = "userId";
    static final String ATTR_CRS = "crs";
    private static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");
    private static final int SEND_TIME_LIMIT_MS = 5000;
    private static final int BUFFER_LIMIT = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(HelpNotifier.class);

    private final Map<Long, Set<WebSocketSession>> sessions = new ConcurrentHashMap<>();
    private final ObjectMapper mapper;
    private final Clock clock;

    public HelpNotifier(ObjectMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    void register(WebSocketSession raw) {
        long userId = (Long) raw.getAttributes().get(ATTR_USER);
        WebSocketSession s = new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, BUFFER_LIMIT);
        sessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(s);
    }

    void unregister(WebSocketSession raw) {
        Object userId = raw.getAttributes().get(ATTR_USER);
        if (userId == null) {
            return;
        }
        Set<WebSocketSession> set = sessions.get((Long) userId);
        if (set != null) {
            set.removeIf(s -> !s.isOpen() || s.getId().equals(raw.getId()));
        }
    }

    /** 这个用户有没有打开的推送连接。 */
    public boolean connected(long userId) {
        Set<WebSocketSession> set = sessions.get(userId);
        return set != null && set.stream().anyMatch(WebSocketSession::isOpen);
    }

    /**
     * 推送给一个用户的所有连接；payload 按连接的坐标系生成。返回送达的连接数。
     */
    public int send(long userId, String type, Function<Crs, Map<String, Object>> payload) {
        Set<WebSocketSession> set = sessions.get(userId);
        if (set == null) {
            return 0;
        }
        int delivered = 0;
        for (WebSocketSession s : set) {
            if (!s.isOpen()) {
                continue;
            }
            Crs crs = (Crs) s.getAttributes().getOrDefault(ATTR_CRS, Crs.GCJ02);
            try {
                s.sendMessage(new TextMessage(envelope(type, payload.apply(crs))));
                delivered++;
            } catch (IOException | RuntimeException e) {
                log.warn("推送 {} 给用户 {} 失败：{}", type, userId, e.getMessage());
            }
        }
        return delivered;
    }

    /** 只回给发消息的那个连接（心跳 PONG），通过登记时包装过的会话发送，避免并发写。 */
    void reply(WebSocketSession raw, String type, Map<String, Object> payload) {
        Object userId = raw.getAttributes().get(ATTR_USER);
        Set<WebSocketSession> set = userId == null ? null : sessions.get((Long) userId);
        if (set == null) {
            return;
        }
        for (WebSocketSession s : set) {
            if (s.getId().equals(raw.getId()) && s.isOpen()) {
                try {
                    s.sendMessage(new TextMessage(envelope(type, payload)));
                } catch (IOException | RuntimeException e) {
                    log.warn("回复 {} 失败：{}", type, e.getMessage());
                }
            }
        }
    }

    String envelope(String type, Map<String, Object> payload) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("id", UUID.randomUUID().toString());
        m.put("ts", OffsetDateTime.ofInstant(clock.instant(), CHINA).toString());
        m.put("payload", payload);
        try {
            return mapper.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("推送消息序列化失败", e);
        }
    }
}
