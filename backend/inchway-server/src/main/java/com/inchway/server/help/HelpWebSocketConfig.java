package com.inchway.server.help;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.Crs;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 求助推送的 WebSocket 入口 {@code /ws?token=…&crs=GCJ02}（规划 §4.6：WebSocket 在连接参数里带 token）。
 * 客户端发 PING，服务端回 PONG（心跳 25 秒）；客户端到服务端的业务操作都走 REST。
 */
@Configuration
@EnableWebSocket
public class HelpWebSocketConfig implements WebSocketConfigurer {

    private final HelpSocketHandler handler;
    private final TokenHandshakeInterceptor interceptor;

    public HelpWebSocketConfig(HelpSocketHandler handler, TokenHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // 小程序、H5、鸿蒙都会连；鉴权靠令牌，不靠来源
        registry.addHandler(handler, "/ws").addInterceptors(interceptor).setAllowedOriginPatterns("*");
    }

    /** 握手时校验令牌，记下用户和坐标系；令牌无效返回 401。 */
    @Component
    static class TokenHandshakeInterceptor implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Map<String, Object> attributes) {
            Map<String, String> query = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams()
                    .toSingleValueMap();
            String token = query.get("token");
            Object loginId = token == null || token.isBlank() ? null : StpUtil.getLoginIdByToken(token.trim());
            if (loginId == null) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            attributes.put(HelpNotifier.ATTR_USER, Long.parseLong(loginId.toString()));
            attributes.put(HelpNotifier.ATTR_CRS, Crs.parse(query.get("crs")));
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler,
                                   Exception exception) {
            // 无需处理
        }
    }

    /** 连接建立后登记，断开后注销；只处理心跳。 */
    @Component
    static class HelpSocketHandler extends TextWebSocketHandler {

        private final HelpNotifier notifier;
        private final ObjectMapper mapper;

        HelpSocketHandler(HelpNotifier notifier, ObjectMapper mapper) {
            this.notifier = notifier;
            this.mapper = mapper;
        }

        @Override
        public void afterConnectionEstablished(WebSocketSession session) {
            notifier.register(session);
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
            JsonNode node = mapper.readTree(message.getPayload());
            if ("PING".equals(node.path("type").asText())) {
                notifier.reply(session, "PONG", Map.of());
            }
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            notifier.unregister(session);
        }
    }
}
