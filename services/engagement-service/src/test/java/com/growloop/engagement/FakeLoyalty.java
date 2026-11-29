package com.growloop.engagement;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-in for Loyalty's internal bonus API and program-type read, and Identity's token endpoint, with the same idempotency
 * rules as the real service and failure switches: {@code down} (503 everywhere), {@code losePostResponse} (applied, then 500).
 */
final class FakeLoyalty {

    static final FakeLoyalty INSTANCE = new FakeLoyalty();

    record Bonus(UUID bonusId, UUID customerId, UUID businessId, String type, long amount, UUID ledgerEntryId) {
    }

    final Map<UUID, String> programs = new ConcurrentHashMap<>();
    final Map<UUID, Bonus> bonuses = new ConcurrentHashMap<>();
    final AtomicInteger posts = new AtomicInteger();
    volatile boolean down;
    volatile boolean losePostResponse;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;

    private FakeLoyalty() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8));
            server.createContext("/internal/v1/oauth/token", ex -> send(ex, 200,
                    "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"loyalty.bonuses\"}"));
            server.createContext("/internal/v1/loyalty/", this::handle);
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    String uri() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    void reset() {
        down = false;
        losePostResponse = false;
    }

    long total(UUID customerId) {
        return bonuses.values().stream().filter(b -> b.customerId().equals(customerId)).mapToLong(Bonus::amount).sum();
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        if (!"Bearer service-token".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            send(ex, 401, problem("UNAUTHORIZED"));
            return;
        }
        if (down) {
            send(ex, 503, problem("SERVICE_UNAVAILABLE"));
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (path.equals("/internal/v1/loyalty/programs/activated")) {
            UUID business = UUID.fromString(ex.getRequestURI().getQuery().replace("businessId=", ""));
            String type = programs.get(business);
            send(ex, type == null ? 404 : 200, type == null ? problem("NO_LOYALTY_PROGRAM")
                    : "{\"businessId\":\"" + business + "\",\"programId\":\"" + UUID.randomUUID() + "\",\"loyaltyType\":\"" + type
                            + "\",\"status\":\"ACTIVE\",\"rewardThreshold\":5}");
            return;
        }
        if (path.equals("/internal/v1/loyalty/bonuses")) {
            posts.incrementAndGet();
            JsonNode body = json.readTree(ex.getRequestBody().readAllBytes());
            UUID id = UUID.fromString(body.get("bonusId").asString());
            UUID customer = UUID.fromString(body.get("customerId").asString());
            UUID business = UUID.fromString(body.get("businessId").asString());
            String type = body.get("loyaltyType").asString();
            long amount = body.get("amount").asLong();
            Bonus existing = bonuses.get(id);
            if (existing == null) {
                String program = programs.get(business);
                if (program == null) {
                    send(ex, 422, problem("NO_LOYALTY_PROGRAM"));
                    return;
                }
                if (!program.equals(type)) {
                    send(ex, 422, problem("LOYALTY_TYPE_MISMATCH"));
                    return;
                }
                existing = new Bonus(id, customer, business, type, amount, UUID.randomUUID());
                bonuses.put(id, existing);
                if (losePostResponse) {
                    send(ex, 500, problem("INTERNAL_ERROR"));
                    return;
                }
                send(ex, 201, view(existing));
                return;
            }
            if (losePostResponse) {
                send(ex, 500, problem("INTERNAL_ERROR"));
                return;
            }
            send(ex, existing.amount() == amount ? 200 : 422, existing.amount() == amount ? view(existing) : problem("IDEMPOTENCY_MISMATCH"));
            return;
        }
        UUID id = UUID.fromString(path.substring("/internal/v1/loyalty/bonuses/".length()));
        Bonus b = bonuses.get(id);
        send(ex, 200, b == null ? "{\"bonusId\":\"" + id + "\",\"status\":\"NONE\",\"bonus\":null}"
                : "{\"bonusId\":\"" + id + "\",\"status\":\"POSTED\",\"bonus\":" + view(b) + "}");
    }

    private static String view(Bonus b) {
        return "{\"bonusId\":\"" + b.bonusId() + "\",\"ledgerEntryId\":\"" + b.ledgerEntryId() + "\",\"accountId\":\"" + UUID.randomUUID()
                + "\",\"customerId\":\"" + b.customerId() + "\",\"businessId\":\"" + b.businessId() + "\",\"loyaltyType\":\"" + b.type() + "\",\"amount\":"
                + b.amount() + ",\"balanceAfter\":" + b.amount() + ",\"createdAt\":\"2026-12-01T00:00:00Z\"}";
    }

    private static String problem(String code) {
        return "{\"code\":\"" + code + "\",\"title\":\"" + code + "\",\"status\":0}";
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
