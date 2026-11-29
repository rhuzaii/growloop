package com.growloop.rewards;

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
 * A stand-in for Loyalty's internal hold API (contracts/loyalty/openapi.yaml tag "internal") and Identity's token
 * endpoint, with the same idempotency rules as the real service, plus failure switches for recovery tests:
 * {@code down} (every call answers 503), {@code loseConsumeResponse} (consume is applied, then 500 is returned).
 */
final class FakeLoyalty {

    static final FakeLoyalty INSTANCE = new FakeLoyalty();

    record Hold(UUID holdId, UUID customerId, UUID businessId, String type, long amount, String status, UUID ledgerEntryId, boolean tombstone) {
    }

    final Map<String, Long> balances = new ConcurrentHashMap<>(); // customerId:businessId → posted balance
    final Map<UUID, String> programs = new ConcurrentHashMap<>(); // businessId → loyaltyType
    final Map<UUID, Hold> holds = new ConcurrentHashMap<>();
    final AtomicInteger consumeCalls = new AtomicInteger();
    final AtomicInteger createCalls = new AtomicInteger();
    final AtomicInteger tokenCalls = new AtomicInteger();
    volatile boolean down;
    volatile boolean loseConsumeResponse;
    volatile boolean programsDown;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;

    private FakeLoyalty() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(16));
            server.createContext("/internal/v1/oauth/token", ex -> {
                tokenCalls.incrementAndGet();
                send(ex, 200, "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"loyalty.holds\"}");
            });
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
        loseConsumeResponse = false;
        programsDown = false;
    }

    void balance(UUID customerId, UUID businessId, long balance) {
        balances.put(customerId + ":" + businessId, balance);
    }

    long balance(UUID customerId, UUID businessId) {
        return balances.getOrDefault(customerId + ":" + businessId, 0L);
    }

    long held(UUID customerId, UUID businessId) {
        return holds.values().stream().filter(h -> "HELD".equals(h.status()) && customerId.equals(h.customerId()) && businessId.equals(h.businessId()))
                .mapToLong(Hold::amount).sum();
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        if (!"Bearer service-token".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            send(ex, 401, problem("UNAUTHORIZED"));
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (path.equals("/internal/v1/loyalty/programs/activated")) {
            if (programsDown || down) {
                send(ex, 503, problem("SERVICE_UNAVAILABLE"));
                return;
            }
            UUID business = UUID.fromString(ex.getRequestURI().getQuery().replace("businessId=", ""));
            String type = programs.get(business);
            send(ex, type == null ? 404 : 200, type == null ? problem("NO_LOYALTY_PROGRAM")
                    : "{\"businessId\":\"" + business + "\",\"programId\":\"" + UUID.randomUUID() + "\",\"loyaltyType\":\"" + type
                            + "\",\"status\":\"ACTIVE\",\"rewardThreshold\":5}");
            return;
        }
        if (down) {
            send(ex, 503, problem("SERVICE_UNAVAILABLE"));
            return;
        }
        if (path.equals("/internal/v1/loyalty/holds")) {
            create(ex);
            return;
        }
        String[] parts = path.substring("/internal/v1/loyalty/holds/".length()).split("/");
        UUID holdId = UUID.fromString(parts[0]);
        Hold hold = holds.get(holdId);
        if (parts.length == 1) {
            send(ex, 200, hold == null ? "{\"holdId\":\"" + holdId + "\",\"status\":\"NONE\",\"hold\":null}"
                    : "{\"holdId\":\"" + holdId + "\",\"status\":\"" + hold.status() + "\",\"hold\":" + (hold.tombstone() ? "null" : view(hold)) + "}");
            return;
        }
        switch (parts[1]) {
            case "consume" -> {
                consumeCalls.incrementAndGet();
                if (hold == null) {
                    send(ex, 404, problem("HOLD_NOT_FOUND"));
                    return;
                }
                if ("RELEASED".equals(hold.status())) {
                    send(ex, 409, problem("HOLD_RELEASED"));
                    return;
                }
                if ("HELD".equals(hold.status())) {
                    hold = new Hold(holdId, hold.customerId(), hold.businessId(), hold.type(), hold.amount(), "CONSUMED", UUID.randomUUID(), false);
                    holds.put(holdId, hold);
                    String key = hold.customerId() + ":" + hold.businessId();
                    balances.merge(key, -hold.amount(), Long::sum);
                }
                if (loseConsumeResponse) {
                    send(ex, 500, problem("INTERNAL_ERROR"));
                    return;
                }
                send(ex, 200, view(hold));
            }
            case "release" -> {
                if (hold == null) {
                    holds.put(holdId, new Hold(holdId, null, null, null, 0, "RELEASED", null, true));
                    send(ex, 200, "{\"holdId\":\"" + holdId + "\",\"status\":\"RELEASED\",\"hold\":null}");
                    return;
                }
                if ("CONSUMED".equals(hold.status())) {
                    send(ex, 409, problem("HOLD_CONSUMED"));
                    return;
                }
                hold = new Hold(holdId, hold.customerId(), hold.businessId(), hold.type(), hold.amount(), "RELEASED", null, hold.tombstone());
                holds.put(holdId, hold);
                send(ex, 200, "{\"holdId\":\"" + holdId + "\",\"status\":\"RELEASED\",\"hold\":" + (hold.tombstone() ? "null" : view(hold)) + "}");
            }
            default -> send(ex, 404, problem("NOT_FOUND"));
        }
    }

    private void create(HttpExchange ex) throws IOException {
        createCalls.incrementAndGet();
        JsonNode body = json.readTree(ex.getRequestBody().readAllBytes());
        UUID holdId = UUID.fromString(body.get("holdId").asString());
        UUID customer = UUID.fromString(body.get("customerId").asString());
        UUID business = UUID.fromString(body.get("businessId").asString());
        String type = body.get("loyaltyType").asString();
        long amount = body.get("amount").asLong();
        Hold existing = holds.get(holdId);
        if (existing != null) {
            if ("RELEASED".equals(existing.status())) {
                send(ex, 409, problem("HOLD_RELEASED"));
            } else if (!customer.equals(existing.customerId()) || amount != existing.amount()) {
                send(ex, 422, problem("IDEMPOTENCY_MISMATCH"));
            } else {
                send(ex, 200, view(existing));
            }
            return;
        }
        String programType = programs.get(business);
        if (programType == null || !balances.containsKey(customer + ":" + business)) {
            send(ex, 409, problem("LOYALTY_ACCOUNT_NOT_FOUND"));
            return;
        }
        if (!programType.equals(type)) {
            send(ex, 422, problem("LOYALTY_TYPE_MISMATCH"));
            return;
        }
        if (balance(customer, business) - held(customer, business) < amount) {
            send(ex, 409, problem("INSUFFICIENT_AVAILABLE_BALANCE"));
            return;
        }
        Hold hold = new Hold(holdId, customer, business, type, amount, "HELD", null, false);
        holds.put(holdId, hold);
        send(ex, 201, view(hold));
    }

    private String view(Hold h) {
        return "{\"holdId\":\"" + h.holdId() + "\",\"status\":\"" + h.status() + "\",\"customerId\":\"" + h.customerId() + "\",\"businessId\":\""
                + h.businessId() + "\",\"accountId\":\"" + UUID.nameUUIDFromBytes((h.customerId() + ":" + h.businessId()).getBytes(StandardCharsets.UTF_8))
                + "\",\"loyaltyType\":\"" + h.type() + "\",\"amount\":" + h.amount() + ",\"availableBalanceAfter\":0,\"ledgerEntryId\":"
                + (h.ledgerEntryId() == null ? "null" : "\"" + h.ledgerEntryId() + "\"") + ",\"createdAt\":\"2026-11-29T10:00:00Z\",\"resolvedAt\":null}";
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
