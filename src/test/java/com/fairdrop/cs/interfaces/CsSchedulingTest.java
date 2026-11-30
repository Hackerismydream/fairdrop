package com.fairdrop.cs.interfaces;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fairdrop.cs.application.CsActionService;
import com.fairdrop.cs.application.CsProperties;
import com.fairdrop.cs.application.CsTurnService;
import com.fairdrop.cs.domain.AgentGateway;
import com.fairdrop.cs.domain.CsRepository;
import com.fairdrop.draw.DrawRunner;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

class CsSchedulingTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    @Import(CsJobs.class)
    @ComponentScan(
            basePackageClasses = DrawRunner.class,
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.REGEX,
                            pattern = "com\\.fairdrop\\.draw\\.DrawSchedule"))
    static class Jobs {}

    private static Map<String, Set<String>> executors(ApplicationContext context) {
        var result = new TreeMap<String, Set<String>>();
        for (var type :
                List.of(TaskScheduler.class, ScheduledExecutorService.class, Executor.class)) {
            result.put(type.getSimpleName(), Set.of(context.getBeanNamesForType(type)));
        }
        return result;
    }

    @Test
    void enablingCsKeepsBootExecutorsAndIsolatesEachMaintenanceTaskFromDraw() {
        var agent = mock(AgentGateway.class);
        var actions = mock(CsActionService.class);
        var repo = mock(CsRepository.class);
        var draw = mock(DrawRunner.class);
        var runner =
                new ApplicationContextRunner()
                        .withConfiguration(
                                AutoConfigurations.of(
                                        TaskExecutionAutoConfiguration.class,
                                        TaskSchedulingAutoConfiguration.class))
                        .withUserConfiguration(Jobs.class)
                        .withBean(AgentGateway.class, () -> agent)
                        .withBean(CsActionService.class, () -> actions)
                        .withBean(CsRepository.class, () -> repo)
                        .withBean(CsProperties.class, () -> mock(CsProperties.class))
                        .withBean(CsTurnService.class, () -> mock(CsTurnService.class))
                        .withBean(DrawRunner.class, () -> draw);
        var baseline = new AtomicReference<Map<String, Set<String>>>();
        runner.withPropertyValues("fairdrop.cs.enabled=false")
                .run(
                        context -> {
                            assertThat(context).doesNotHaveBean(CsJobs.class);
                            baseline.set(executors(context));
                            assertThat(context.getBeanNamesForType(TaskScheduler.class))
                                    .contains("taskScheduler");
                            assertThat(context.getBeanNamesForType(Executor.class))
                                    .contains("applicationTaskExecutor");
                        });
        var drawThread = new CompletableFuture<String>();
        doAnswer(call -> drawThread.complete(Thread.currentThread().getName())).when(draw).tick();
        runner.withPropertyValues("fairdrop.cs.enabled=true")
                .run(
                        context -> {
                            assertThat(executors(context)).isEqualTo(baseline.get());
                            var jobs = context.getBean(CsJobs.class);
                            var detach = new CompletableFuture<String>();
                            var compensate = new CompletableFuture<String>();
                            var purge = new CompletableFuture<String>();
                            doAnswer(call -> detach.complete(Thread.currentThread().getName()))
                                    .when(agent)
                                    .detachIdle();
                            doAnswer(call -> compensate.complete(Thread.currentThread().getName()))
                                    .when(actions)
                                    .compensate();
                            when(repo.stale(any(Duration.class), eq(true)))
                                    .thenAnswer(
                                            call -> {
                                                purge.complete(Thread.currentThread().getName());
                                                return List.of();
                                            });
                            when(agent.ownsDirectory()).thenReturn(true);
                            jobs.purge();
                            jobs.detach();
                            jobs.actions();
                            for (var sample : List.of(purge, detach, compensate)) {
                                assertThat(sample.get(5, TimeUnit.SECONDS))
                                        .startsWith("cs-maintenance");
                            }
                            assertThat(drawThread.get(5, TimeUnit.SECONDS))
                                    .startsWith("scheduling-");
                        });
    }
}
