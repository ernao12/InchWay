package com.inchway.server.help;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 真实的 WebSocket 连接（起一个随机端口的服务）：握手要带有效令牌；心跳 PING → PONG；
 * 求助者用 REST 发起求助后，志愿者的连接收到 HELP_NEW。
 */
@RequiresDatabase
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HelpWebSocketDbTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        AbstractDbTest.testDatabase(registry);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper mapper;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("握手要带有效令牌；PING 回 PONG；REST 发起的求助推送到志愿者的连接")
    void socketFlow() throws Exception {
        StandardWebSocketClient client = new StandardWebSocketClient();
        BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
        TextWebSocketHandler handler = new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
                inbox.add(mapper.readTree(message.getPayload()));
            }
        };

        ExecutionException rejected = assertThrows(ExecutionException.class,
                () -> client.execute(handler, "ws://localhost:" + port + "/ws?token=not-a-token").get(5, TimeUnit.SECONDS));
        assertEquals(true, rejected.getMessage() != null);

        String volunteer = login("volunteer2");
        WebSocketSession ws = client.execute(handler, "ws://localhost:" + port + "/ws?crs=WGS84&token=" + volunteer)
                .get(5, TimeUnit.SECONDS);
        try {
            ws.sendMessage(new TextMessage("{\"type\":\"PING\",\"id\":\"1\"}"));
            assertEquals("PONG", inbox.poll(5, TimeUnit.SECONDS).get("type").asText());

            double lng = 122.97;
            double lat = 31.23;
            put(volunteer, "/api/v1/me/consents/HELP", Map.of("policyVersion", "v1"));
            post(volunteer, "/api/v1/volunteers/me/online", Map.of("lng", lng, "lat", lat + 0.003, "crs", "WGS84"), null);
            String requester = login("admin");
            put(requester, "/api/v1/me/consents/HELP", Map.of("policyVersion", "v1"));
            JsonNode created = post(requester, "/api/v1/help-requests",
                    Map.of("lng", lng, "lat", lat, "crs", "WGS84", "needType", "GUIDE_CROSSING"),
                    "help-" + UUID.randomUUID());
            long id = created.at("/data/help/id").asLong();
            JsonNode pushed = inbox.poll(5, TimeUnit.SECONDS);
            assertEquals("HELP_NEW", pushed.get("type").asText());
            assertEquals(id, pushed.at("/payload/helpId").asLong());
            assertEquals(lng, pushed.at("/payload/lng").asDouble(), 1e-9, "按连接声明的 WGS84 给坐标");
            post(requester, "/api/v1/help-requests/" + id + "/cancel", null, null);
        } finally {
            ws.close();
        }
    }

    private String login(String username) throws Exception {
        JsonNode r = post(null, "/api/v1/auth/login",
                Map.of("username", username, "password", AbstractDbTest.DEMO_PASSWORD), null);
        return r.at("/data/token").asText();
    }

    private JsonNode put(String token, String path, Object body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return mapper.readTree(resp.body());
    }

    private JsonNode post(String token, String path, Object body, String idempotencyKey) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return mapper.readTree(resp.body());
    }
}
