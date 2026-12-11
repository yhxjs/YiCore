/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yicore.api.action.*;
import com.yicore.api.gateway.GatewaySignatures;
import com.yicore.api.gateway.GatewayActionContract;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.yicore.api.gateway.GatewayProtocol.*;

/** 一个实例对应一个网关；将注解业务对象发布成 HTTP RPC，并主动注册、续约和下线。 */
public final class GatewayClient implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(GatewayClient.class.getName());
    public record Config(String platformUrl, String gatewayCode, String instanceId, String endpoint,
                         String bindHost, int port, String accessKey, String secret, int nonceCapacity) {
        public static final int DEFAULT_NONCE_CAPACITY = 100_000;
        public static final int MAX_NONCE_CAPACITY = 1_000_000;

        public Config {
            if (nonceCapacity < 1 || nonceCapacity > MAX_NONCE_CAPACITY)
                throw new IllegalArgumentException("nonceCapacity must be between 1 and " + MAX_NONCE_CAPACITY);
        }

    }
    private record Handler(Object bean, Method method, Action action) { }
    private final Config config;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Handler> handlers = new TreeMap<>();
    private final GatewayNonceCache nonces;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "yicore-gateway-heartbeat"));
    private final GatewayRequestExecutor workers = new GatewayRequestExecutor();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean registered;
    private HttpServer server;

    public GatewayClient(Config config, Object... actions) {
        this.config = Objects.requireNonNull(config);
        this.nonces = new GatewayNonceCache(config.nonceCapacity(), Clock.systemUTC());
        if (config.accessKey() == null || config.accessKey().isBlank() || config.secret() == null
                || Base64.getUrlDecoder().decode(config.secret()).length != 32) throw new IllegalArgumentException("网关接入凭证无效");
        if (config.gatewayCode() == null || !config.gatewayCode().matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
                || config.instanceId() == null || !config.instanceId().matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")) throw new IllegalArgumentException("网关或实例标识无效");
        for (Object bean : actions) scan(bean);
        if (handlers.isEmpty()) throw new IllegalArgumentException("至少需要一个 @ActionMethod 动作");
    }

    public synchronized void start() throws IOException {
        if (closed.get() || !started.compareAndSet(false, true)) throw new IllegalStateException("网关接入端已启动或关闭");
        URI endpoint = URI.create(config.endpoint());
        String path = endpoint.getPath();
        if (!Set.of("http", "https").contains(endpoint.getScheme()) || path == null || path.isBlank() || endpoint.getQuery() != null || endpoint.getFragment() != null) throw new IllegalArgumentException("请配置完整的 HTTP RPC 地址");
        server = HttpServer.create(new InetSocketAddress(config.bindHost(), config.port()), 64);
        server.createContext(path, this::invoke);
        server.setExecutor(workers); server.start();
        heartbeat.scheduleWithFixedDelay(this::renew, 0, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    public boolean isRegistered() { return registered; }
    public List<Action> actions() { return handlers.values().stream().map(Handler::action).toList(); }

    private void renew() {
        if (closed.get()) return;
        try {
            var payload = registered ? Map.<String, Object>of() : Map.<String, Object>of("endpoint", config.endpoint(), "actions", actions());
            registered = registry(registered ? "HEARTBEAT" : "REGISTER", payload).success();
        } catch (Exception e) {
            registered = false;
            System.getLogger(GatewayClient.class.getName()).log(System.Logger.Level.WARNING, "网关注册或心跳失败，将在下一周期重试: " + e.getClass().getSimpleName());
        }
    }

    private Response registry(String method, Map<String, Object> payload) throws Exception {
        String nonce = UUID.randomUUID().toString(), timestamp = Long.toString(System.currentTimeMillis());
        byte[] body = json.writeValueAsBytes(new Request(VERSION, nonce, method, config.gatewayCode(), config.instanceId(), payload));
        HttpRequest request = HttpRequest.newBuilder(URI.create(config.platformUrl().replaceAll("/+$", "") + REGISTRY_PATH))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").header(KEY, config.accessKey()).header(TIME, timestamp).header(NONCE, nonce)
                .header(SIGNATURE, GatewaySignatures.sign(config.secret(), "REQUEST", config.accessKey(), timestamp, nonce, body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var response = http.send(request, info -> new LimitedBody());
        if (!GatewaySignatures.verify(config.secret(), "RESPONSE", config.accessKey(), timestamp, nonce, response.body(), response.headers().firstValue(SIGNATURE).orElse(null))) throw new IOException("注册响应签名无效");
        var result = json.readValue(response.body(), Response.class);
        if (!VERSION.equals(result.version()) || !nonce.equals(result.requestId())) throw new IOException("注册响应标识无效");
        if (!result.success()) System.getLogger(GatewayClient.class.getName()).log(System.Logger.Level.WARNING, "网关接入失败: " + result.code() + " " + result.message());
        return result;
    }

    private void invoke(HttpExchange exchange) throws IOException {
        boolean authenticated = false; int status = 200; Response result;
        String actionCode = null;
        String nonce = exchange.getRequestHeaders().getFirst(NONCE), timestamp = exchange.getRequestHeaders().getFirst(TIME);
        try {
            if (!"POST".equals(exchange.getRequestMethod()) || !exchange.getRequestURI().getPath().equals(URI.create(config.endpoint()).getPath())) throw new RpcFailure(404, "NOT_FOUND", "RPC 入口不存在");
            if (!config.accessKey().equals(exchange.getRequestHeaders().getFirst(KEY)) || timestamp == null
                    || nonce == null || exchange.getRequestHeaders().getFirst(SIGNATURE) == null) throw new RpcFailure(401, "UNAUTHORIZED", "调用签名无效");
            byte[] body = exchange.getRequestBody().readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) throw new RpcFailure(413, "TOO_LARGE", "请求过大");
            workers.requestReadComplete();
            if (!config.accessKey().equals(exchange.getRequestHeaders().getFirst(KEY))
                    || !GatewaySignatures.verify(config.secret(), "REQUEST", config.accessKey(), timestamp, nonce, body, exchange.getRequestHeaders().getFirst(SIGNATURE))) throw new RpcFailure(401, "UNAUTHORIZED", "调用签名无效");
            authenticated = true; reserve(nonce, Long.parseLong(timestamp));
            Request request = json.readValue(body, Request.class);
            if (!VERSION.equals(request.version()) || !nonce.equals(request.requestId()) || !"INVOKE".equals(request.method())
                    || !config.gatewayCode().equals(request.gatewayCode()) || !config.instanceId().equals(request.instanceId()) || request.payload() == null) throw new RpcFailure(400, "INVALID_REQUEST", "调用协议无效");
            Handler handler = handlers.get(String.valueOf(request.payload().get("actionCode")));
            if (handler == null) throw new RpcFailure(404, "ACTION_MISSING", "动作不存在");
            // Check endpoint changes before business side effects.
            if (!GatewayActionContract.hash(handler.action()).equals(request.payload().get("actionContractHash")))
                throw new RpcFailure(409, "CONTRACT_MISMATCH", "动作契约不匹配，请重新校验并发布");
            actionCode = handler.action().code();
            if (!(request.payload().get("params") instanceof Map<?, ?> params)) throw new RpcFailure(400, "INVALID_PARAMS", "动作参数必须为 JSON 对象");
            Object[] args = new Object[handler.action().params().size()];
            for (int i = 0; i < args.length; i++) {
                Param param = handler.action().params().get(i); Object value = params.get(param.name());
                if (param.required() && (value == null || value instanceof String text && text.isBlank())) throw new RpcFailure(400, "INVALID_PARAMS", "缺少参数: " + param.name());
                if (value != null && !param.enumOptions().isEmpty() && !param.enumOptions().contains(String.valueOf(value))) throw new RpcFailure(400, "INVALID_PARAMS", "参数选项无效: " + param.name());
                args[i] = json.convertValue(value, json.getTypeFactory().constructType(handler.method().getGenericParameterTypes()[i]));
            }
            Object value = handler.method().invoke(handler.bean(), args);
            result = new Response(VERSION, nonce, true, "OK", "", value);
        } catch (RpcFailure e) { status = e.status; result = new Response(VERSION, nonce, false, e.code, e.getMessage(), null); }
        catch (InvocationTargetException e) {
            logFailure("ACTION", nonce, actionCode, e);
            status = 200; result = new Response(VERSION, nonce, false, "ACTION_FAILED", "业务动作执行失败", null);
        }
        catch (Exception e) {
            if (authenticated) logFailure("REQUEST", nonce, actionCode, e);
            status = 400; result = new Response(VERSION, nonce, false, "INVALID_REQUEST", "调用参数或结果无效", null);
        }
        byte[] body;
        try {
            body = json.writeValueAsBytes(result);
            if (body.length > MAX_BYTES) throw new IOException("结果过大");
        } catch (Exception e) {
            if (authenticated) logFailure("RESULT", nonce, actionCode, e);
            status = 500; body = json.writeValueAsBytes(new Response(VERSION, nonce, false, "INVALID_RESULT", "动作返回值无法传输", null));
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        if (authenticated) exchange.getResponseHeaders().set(SIGNATURE, GatewaySignatures.sign(config.secret(), "RESPONSE", config.accessKey(), timestamp, nonce, body));
        workers.beginResponse();
        try { exchange.sendResponseHeaders(status, body.length); exchange.getResponseBody().write(body); }
        finally { exchange.close(); }
    }

    /** Keep local diagnostics without logging payloads, credentials or exception messages. */
    private void logFailure(String phase, String requestId, String action, Throwable failure) {
        Throwable root = failure;
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable current = failure; current != null && seen.size() < 32 && seen.add(current); current = current.getCause())
            root = current;
        String frames = Arrays.stream(root.getStackTrace()).limit(8).map(StackTraceElement::toString)
                .collect(java.util.stream.Collectors.joining(" <- "));
        String safeAction = action != null && action.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}") ? action : "<unknown>";
        LOG.log(System.Logger.Level.WARNING, "gateway invocation failed phase=" + phase + " requestId=" + requestId
                + " gateway=" + config.gatewayCode() + " instance=" + config.instanceId() + " action=" + safeAction
                + " failureType=" + failure.getClass().getName() + " rootType=" + root.getClass().getName() + " frames=" + frames);
    }

    private void reserve(String nonce, long verifiedTimestamp) {
        switch (nonces.reserve(nonce, verifiedTimestamp)) {
            case ACCEPTED -> { }
            case REPLAY -> throw new RpcFailure(409, "REPLAY", "重复调用已拒绝");
            case FULL -> throw new RpcFailure(503, "NONCE_CAPACITY_EXCEEDED", "防重放缓存容量已满");
        }
    }

    private void scan(Object bean) {
        Class<?> type = bean.getClass();
        while (type.getName().contains("$$")) type = type.getSuperclass();
        ActionSubject subject = type.getAnnotation(ActionSubject.class);
        if (subject == null || !subject.code().equals(config.gatewayCode())) throw new IllegalArgumentException("@ActionSubject 必须与配置的网关标识一致");
        for (Method method : type.getMethods()) {
            ActionMethod annotation = method.getAnnotation(ActionMethod.class);
            if (annotation == null) continue;
            var params = new ArrayList<Param>(); var names = new HashSet<String>();
            for (var parameter : method.getParameters()) {
                ActionParam p = parameter.getAnnotation(ActionParam.class);
                if (p == null || !names.add(p.name())) throw new IllegalArgumentException("动作参数需使用不重复的 @ActionParam");
                params.add(new Param(p.name(), p.label(), p.type(), p.required(), List.of(p.enumOptions()), p.defaultValue(), p.desc()));
            }
            var action = new Action(annotation.code(), annotation.name(), annotation.desc(), method.getReturnType() == void.class || method.getReturnType() == Void.class, List.copyOf(params));
            if (handlers.putIfAbsent(action.code(), new Handler(bean, method, action)) != null) throw new IllegalArgumentException("动作标识重复: " + action.code());
        }
    }

    @Override public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        heartbeat.shutdownNow();
        if (registered) try { registry("UNREGISTER", Map.of()); } catch (Exception ignored) { /* 租约到期后平台自动下线。 */ }
        registered = false;
        if (server != null) server.stop(1);
        workers.close(); http.shutdownNow();
    }
    private static final class RpcFailure extends RuntimeException {
        final int status; final String code;
        RpcFailure(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription; private long bytes;
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
        public void onNext(List<ByteBuffer> value) {
            bytes += value.stream().mapToLong(ByteBuffer::remaining).sum();
            if (bytes > MAX_BYTES) { subscription.cancel(); delegate.onError(new IOException("网关响应过大")); }
            else delegate.onNext(value);
        }
        public void onError(Throwable e) { delegate.onError(e); }
        public void onComplete() { delegate.onComplete(); }
    }
}
