package com.fairdrop.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTestContextBootstrapper;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;
import org.springframework.test.context.support.DefaultBootstrapContext;

/**
 * 集成测试共用一个 Spring 上下文。换了配置的测试类会另起一个，跑完要用 @DirtiesContext 关掉，否则它会缓存到整轮结束，
 * 消费者和定时任务一直在后台跑，影响后面的测试类。会不会出错取决于测试类的先后顺序，本机和 CI 不一样，所以在这里查。
 *
 * <p>只算配置，不启动上下文，不需要中间件。
 */
class TestContextIsolationTest {

    /** 没有额外配置的子类，用的就是共用的那个上下文。 */
    static class Shared extends IntegrationTestBase {
    }

    @Test
    void everyClassWithItsOwnContextClosesIt() throws Exception {
        MergedContextConfiguration shared = configurationOf(Shared.class);
        List<String> ownContext = new ArrayList<>();
        List<String> neverClosed = new ArrayList<>();
        for (Class<?> test : springBootTests()) {
            if (configurationOf(test).equals(shared)) {
                continue;
            }
            ownContext.add(test.getSimpleName());
            if (!AnnotatedElementUtils.hasAnnotation(test, DirtiesContext.class)) {
                neverClosed.add(test.getName());
            }
        }
        // 确认扫描和比较都起作用：这两个类肯定有自己的上下文
        assertThat(ownContext).contains("PickupIntegrationTest", "DevProfileIntegrationTest");
        assertThat(neverClosed).as("有自己的上下文，但没有加 @DirtiesContext").isEmpty();
    }

    private static List<Class<?>> springBootTests() throws ClassNotFoundException {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(SpringBootTest.class));
        List<Class<?>> tests = new ArrayList<>();
        for (var candidate : scanner.findCandidateComponents("com.fairdrop")) {
            tests.add(Class.forName(candidate.getBeanClassName(), false, TestContextIsolationTest.class.getClassLoader()));
        }
        return tests;
    }

    private static MergedContextConfiguration configurationOf(Class<?> test) {
        var bootstrapper = new SpringBootTestContextBootstrapper();
        bootstrapper.setBootstrapContext(
                new DefaultBootstrapContext(test, new DefaultCacheAwareContextLoaderDelegate()));
        return bootstrapper.buildMergedContextConfiguration();
    }
}
