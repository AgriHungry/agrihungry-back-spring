package com.agrihungry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** Docker 없이 보이는 D1 증거: 필터가 test-classes를 스캔에서 빼고 main 클래스는 그대로 둔다. */
class TestClassExclusionTest {

    private static Set<String> scan(boolean excludeTestClasses) {
        // @Configuration/@Component 계열(메타 애너테이션 포함)만 후보로 삼는 기본 필터를 쓴다: 앱 스캔과 같은 대상이다.
        var scanner = new ClassPathScanningCandidateComponentProvider(true);
        if (excludeTestClasses) {
            scanner.addExcludeFilter(new TestClassExclusion());
        }
        return scanner.findCandidateComponents("com.agrihungry").stream()
                .map(BeanDefinition::getBeanClassName)
                .collect(Collectors.toSet());
    }

    @Test
    @DisplayName("대조: 필터 없이 스캔하면 test-classes의 설정이 잡히고, 필터를 걸면 test-classes 클래스가 하나도 남지 않는다")
    void scanDropsTestClasses() throws IOException, URISyntaxException {
        Path testClasses = Path.of(TestClassExclusion.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .toAbsolutePath();
        var resolver = new PathMatchingResourcePatternResolver();

        Set<String> without = scan(false);
        Set<String> with = scan(true);

        assertThat(without).contains("com.agrihungry.TestcontainersConfiguration");
        assertThat(with).doesNotContain("com.agrihungry.TestcontainersConfiguration");
        for (String name : with) {
            Resource resource = resolver.getResource("classpath:" + name.replace('.', '/') + ".class");
            assertThat(resource.getFile().toPath().toAbsolutePath().startsWith(testClasses))
                    .as("test-classes의 클래스가 스캔에 남음: %s", name)
                    .isFalse();
        }
        assertThat(with).isNotEmpty().contains("com.agrihungry.notification.controller.NotificationController");
        assertThat(without.size()).isGreaterThan(with.size());
    }
}
