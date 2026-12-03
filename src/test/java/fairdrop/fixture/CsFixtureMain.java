package fairdrop.fixture;

import com.fairdrop.FairdropApplication;
import com.fairdrop.common.InternalCredential;
import com.fairdrop.cs.application.CsTools;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Test classpath only. Observe authenticated requests and hold one real tool at the business
 * boundary.
 */
public class CsFixtureMain {
    public static void main(String[] args) {
        var app = new SpringApplication(FairdropApplication.class, Fixture.class);
        app.addInitializers(com.fairdrop.support.DisposableTestInstance::guardCsFixture);
        app.run(args);
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Fixture {
        @Bean
        static Probe csFixtureProbe() {
            return new Probe();
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> csFixtureFilter(Probe probe) {
            var bean =
                    new FilterRegistrationBean<OncePerRequestFilter>(
                            new OncePerRequestFilter() {
                                @Override
                                protected void doFilterInternal(
                                        HttpServletRequest req,
                                        HttpServletResponse res,
                                        FilterChain chain)
                                        throws IOException, ServletException {
                                    if (req.getAttribute("csTokenHash") != null)
                                        probe.tokens.add(
                                                req.getHeader("Authorization").substring(7));
                                    if (req.getServletPath().equals("/internal/ai/v1/messages"))
                                        probe.modelRequests.incrementAndGet();
                                    chain.doFilter(req, res);
                                }
                            });
            bean.setOrder(-90);
            bean.setAsyncSupported(true);
            return bean;
        }

        @Bean
        ProbeController fixtureControl(
                Probe probe,
                InternalCredential auth,
                JdbcTemplate db,
                @Value("${fixture.log-file}") Path log,
                @Value("${fairdrop.cs.agent.work-dir}") Path agentDirectory) {
            return new ProbeController(probe, auth, db, log, agentDirectory);
        }
    }

    static final class Probe implements BeanPostProcessor {
        final Set<String> tokens = ConcurrentHashMap.newKeySet();
        final AtomicInteger modelRequests = new AtomicInteger();
        final AtomicBoolean arm = new AtomicBoolean();
        volatile CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            if (!(bean instanceof CsTools)) return bean;
            var proxy = new ProxyFactory(bean);
            proxy.addAdvice(
                    (MethodInterceptor)
                            invocation -> {
                                if (invocation.getMethod().getName().equals("call")
                                        && arm.compareAndSet(true, false)) {
                                    entered.countDown();
                                    if (!release.await(20, TimeUnit.SECONDS))
                                        throw new IllegalStateException("test barrier expired");
                                }
                                return invocation.proceed();
                            });
            return proxy.getProxy();
        }
    }

    @RestController
    @org.springframework.context.annotation.Profile("cs-fixture")
    static final class ProbeController {
        final Probe probe;
        final InternalCredential auth;
        final JdbcTemplate db;
        final Path log;
        final Path agentDirectory;

        ProbeController(
                Probe probe,
                InternalCredential auth,
                JdbcTemplate db,
                Path log,
                Path agentDirectory) {
            this.probe = probe;
            this.auth = auth;
            this.db = db;
            this.log = log;
            this.agentDirectory = agentDirectory;
        }

        @PostMapping("/internal/fixture/arm")
        void arm(@RequestHeader("x-api-key") String token) {
            auth.require(token);
            probe.entered = new CountDownLatch(1);
            probe.release = new CountDownLatch(1);
            probe.arm.set(true);
        }

        @PostMapping("/internal/fixture/release")
        void release(@RequestHeader("x-api-key") String token) {
            auth.require(token);
            probe.release.countDown();
        }

        @org.springframework.beans.factory.annotation.Autowired
        com.fairdrop.cs.domain.AgentGateway pool;

        @PostMapping("/internal/fixture/detach-idle")
        void detachIdle(@RequestHeader("x-api-key") String token) {
            auth.require(token);
            pool.detachIdle();
        }

        @GetMapping("/internal/fixture/status")
        Map<String, Object> status(@RequestHeader("x-api-key") String token) {
            auth.require(token);
            return Map.of(
                    "entered",
                    probe.entered.getCount() == 0,
                    "modelRequests",
                    probe.modelRequests.get());
        }

        @GetMapping("/internal/fixture/privacy")
        Map<String, Integer> privacy(@RequestHeader("x-api-key") String token) throws IOException {
            auth.require(token);
            var source =
                    db.queryForList(
                            "SELECT CAST(header AS CHAR) FROM fd_cs_dsh_session UNION ALL SELECT"
                                    + " CAST(event AS CHAR) FROM fd_cs_dsh_event",
                            String.class);
            source.add(Files.readString(log));
            try (var files = Files.walk(agentDirectory)) {
                for (var file :
                        files.filter(p -> p.getFileName().toString().endsWith(".log"))
                                .filter(Files::isRegularFile)
                                .toList()) {
                    source.add(Files.readString(file));
                }
            }
            int hits =
                    (int)
                            source.stream()
                                    .filter(row -> probe.tokens.stream().anyMatch(row::contains))
                                    .count();
            return Map.of("distinctTokens", probe.tokens.size(), "hits", hits);
        }
    }
}
