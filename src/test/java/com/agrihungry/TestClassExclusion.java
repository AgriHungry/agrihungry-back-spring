package com.agrihungry;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

/**
 * 테스트 클래스패스에서 {@code SpringApplication}/{@code SpringApplicationBuilder}로 전체 앱을 띄우면(테스트 프레임워크 컨텍스트가 아니라서
 * {@code TestTypeExcludeFilter}가 없다) 컴포넌트 스캔이 test-classes의 설정·컨트롤러(테스트용 컨테이너 설정, 가짜 러너, 인증 시험 경로 등)까지 잡는다. 이 필터를
 * 초기화 단계에서 단일 빈으로 등록하면({@code application.addInitializers(c -> c.getBeanFactory().registerSingleton(name, new
 * TestClassExclusion()))}) 테스트 출력 디렉터리의 클래스가 스캔에서 빠진다. 스캔이 아닌 직접 등록({@code SpringApplication}의 primary source)은 영향이 없다.
 */
public final class TestClassExclusion extends TypeExcludeFilter {

    private final Path testClasses = testClassesDirectory();

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
        var resource = reader.getResource();
        return resource.isFile() && resource.getFile().toPath().startsWith(testClasses);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TestClassExclusion;
    }

    @Override
    public int hashCode() {
        return TestClassExclusion.class.hashCode();
    }

    private static Path testClassesDirectory() {
        try {
            return Path.of(TestClassExclusion.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
