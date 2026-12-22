package com.agrihungry.member.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.mapper.SessionCleanupMapper;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/** 회원 영역 매퍼 XML이 DB 없이도 읽히는지 본다: {@code <constructor>} resultMap이 생성자·필드와 맞고, 추상 메서드마다 문장이 있다. SQL 실행은 통합 테스트가 본다. */
class MemberMapperXmlTest {

    @Test
    @DisplayName("회원 영역 매퍼 XML 10개가 읽히고 추상 메서드마다 문장이 있다")
    void xmlLoads() throws Exception {
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(mock(DataSource.class));
        factory.setMapperLocations(
                xml("member/FollowMapper"),
                xml("member/MemberMapper"),
                xml("member/MemberSignupConsentMapper"),
                xml("member/SocialAccountMapper"),
                xml("member/MemberPasswordMapper"),
                xml("member/MemberSearchMapper"),
                xml("member/ProfileImageCleanupMapper"),
                xml("member/ProfileMapper"),
                xml("auth/SessionCleanupMapper"),
                xml("auth/ProviderRevocationOutboxMapper"));
        Configuration configuration = factory.getObject().getConfiguration();

        for (Class<?> mapper : List.of(
                FollowMapper.class,
                MemberMapper.class,
                MemberSignupConsentMapper.class,
                SocialAccountMapper.class,
                MemberPasswordMapper.class,
                MemberSearchMapper.class,
                ProfileImageCleanupMapper.class,
                ProfileMapper.class,
                SessionCleanupMapper.class,
                ProviderRevocationOutboxMapper.class)) {
            assertThat(Arrays.stream(mapper.getDeclaredMethods())
                            .filter(method -> !method.isSynthetic() && Modifier.isAbstract(method.getModifiers())))
                    .extracting(Method::getName)
                    .isNotEmpty()
                    .allSatisfy(name -> assertThat(configuration.hasStatement(mapper.getName() + "." + name))
                            .as(name)
                            .isTrue());
        }
    }

    private static Resource xml(String name) {
        return new ClassPathResource("mapper/" + name + ".xml");
    }
}
