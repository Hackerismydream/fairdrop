package com.fairdrop.cs.interfaces;

import com.fairdrop.cs.domain.MountTransports;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.*;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** Each protocol session owns a closable SDK provider and belongs to one ACP mount. */
final class CsMcpTransport extends HttpServlet
        implements McpStreamableServerTransportProvider, MountTransports {
    private static final String ID = "Mcp-Session-Id";
    private static final List<String> VERSIONS = provider().protocolVersions();
    private static final long IDLE = Duration.ofMinutes(30).toNanos();
    private final Map<String, Binding> sessions = new HashMap<>();
    private final Set<String> mounts = new HashSet<>();
    private final LongSupplier clock;
    private final ScheduledExecutorService scanner;
    private volatile McpStreamableServerSession.Factory factory;
    private boolean closed;

    private static final class Binding {
        final String hash;
        final HttpServletStreamableServerTransportProvider sdk = provider();
        String id;
        McpStreamableServerSession session;
        int requests;
        long last;

        Binding(String hash) {
            this.hash = hash;
        }
    }

    CsMcpTransport(LongSupplier clock) {
        this.clock = clock;
        scanner = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "cs-mcp-idle"));
        scanner.scheduleWithFixedDelay(this::sweep, 5, 5, TimeUnit.MINUTES);
    }

    private static HttpServletStreamableServerTransportProvider provider() {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint("/internal/cs/mcp")
                .sessionSweepInterval(null)
                .keepAliveInterval(null)
                .contextExtractor(
                        req ->
                                McpTransportContext.create(
                                        Map.of("hash", req.getAttribute("csTokenHash"))))
                .build();
    }

    public void setSessionFactory(McpStreamableServerSession.Factory factory) {
        this.factory = factory;
    }

    public List<String> protocolVersions() {
        return VERSIONS;
    }

    public synchronized void activate(String hash) {
        if (!closed) mounts.add(hash);
    }

    public void revoke(String hash) {
        List<Binding> expired;
        synchronized (this) {
            mounts.remove(hash);
            expired = sessions.values().stream().filter(b -> b.hash.equals(hash)).toList();
            expired.forEach(b -> sessions.remove(b.id));
        }
        expired.forEach(b -> b.sdk.destroy());
    }

    void sweep() {
        List<Binding> expired;
        synchronized (this) {
            long now = clock.getAsLong();
            expired =
                    sessions.values().stream()
                            .filter(
                                    b ->
                                            b.requests == 0
                                                    && !b.session.hasOpenStream()
                                                    && now - b.last >= IDLE)
                            .toList();
            expired.forEach(b -> sessions.remove(b.id));
        }
        expired.forEach(b -> b.sdk.destroy());
    }

    protected void service(HttpServletRequest req, HttpServletResponse res)
            throws IOException, ServletException {
        String hash = (String) req.getAttribute("csTokenHash"), id = req.getHeader(ID);
        Binding b;
        synchronized (this) {
            if (!mounts.contains(hash)) {
                res.setStatus(401);
                return;
            }
            if (id == null && "POST".equals(req.getMethod())) {
                b = new Binding(hash);
                b.sdk.setSessionFactory(
                        input -> {
                            synchronized (this) {
                                if (!mounts.contains(hash) || b.id != null)
                                    throw new IllegalStateException("挂载已失效或已初始化");
                                var init = factory.startSession(input);
                                b.session = init.session();
                                b.id = b.session.getId();
                                sessions.put(b.id, b);
                                return init;
                            }
                        });
            } else {
                b = sessions.get(id);
                if (b == null) {
                    res.setStatus(404);
                    return;
                }
                if (!b.hash.equals(hash)) {
                    res.setStatus(403);
                    return;
                }
            }
            b.requests++;
            b.last = clock.getAsLong();
        }
        try {
            b.sdk.service((ServletRequest) trackAsync(req, b), res);
        } finally {
            boolean dispose;
            synchronized (this) {
                b.requests--;
                touch(b);
                dispose =
                        (id == null && (sessions.get(b.id) != b || res.getStatus() >= 400))
                                || ("DELETE".equals(req.getMethod()) && res.getStatus() == 200);
                if (dispose) sessions.remove(b.id, b);
            }
            if (dispose) b.sdk.destroy();
        }
    }

    private synchronized void touch(Binding b) {
        if (sessions.get(b.id) == b) b.last = clock.getAsLong();
    }

    private HttpServletRequest trackAsync(HttpServletRequest request, Binding binding) {
        // Register before the SDK releases its stream on completion. A sweep must see
        // either that open stream or the time when it ended.
        var activity =
                new AsyncListener() {
                    public void onComplete(AsyncEvent e) {
                        touch(binding);
                    }

                    public void onError(AsyncEvent e) {
                        touch(binding);
                    }

                    public void onTimeout(AsyncEvent e) {
                        touch(binding);
                    }

                    public void onStartAsync(AsyncEvent e) {
                        e.getAsyncContext().addListener(this);
                    }
                };
        return new HttpServletRequestWrapper(request) {
            @Override
            public AsyncContext startAsync() {
                var async = super.startAsync();
                async.addListener(activity);
                return async;
            }

            @Override
            public AsyncContext startAsync(ServletRequest req, ServletResponse res) {
                var async = super.startAsync(req, res);
                async.addListener(activity);
                return async;
            }
        };
    }

    public synchronized Mono<Void> notifyClient(String id, String method, Object args) {
        var b = sessions.get(id);
        return b == null
                ? Mono.empty()
                : b.sdk.notifyClient(id, method, args).doOnSuccess(v -> touch(b));
    }

    public synchronized Mono<Void> notifyClients(String method, Object args) {
        return Flux.fromIterable(List.copyOf(sessions.values()))
                .flatMap(b -> notifyClient(b.id, method, args))
                .then();
    }

    public Mono<Void> closeGracefully() {
        return Mono.fromRunnable(this::destroy);
    }

    public void destroy() {
        List<Binding> detached;
        synchronized (this) {
            closed = true;
            scanner.shutdownNow();
            mounts.clear();
            detached = List.copyOf(sessions.values());
            sessions.clear();
        }
        detached.forEach(b -> b.sdk.destroy());
        super.destroy();
    }
}
