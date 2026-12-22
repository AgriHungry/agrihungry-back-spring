package com.agrihungry.member.mapper;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;

/**
 * 커넥션을 얻지 못한 실패가 매퍼를 거쳐도 {@link DataAccessException}인지 본다(DB 없음). 로그인·access token 인증·비밀번호 변경·재설정·탈퇴 재인증은 이 타입을 503
 * {@code AUTH_STATE_UNAVAILABLE}로 바꾼다.
 */
class MapperConnectionFailureTest {

    @Test
    @DisplayName("커넥션 획득 실패는 DataAccessException이다")
    void connectionFailureIsDataAccessException() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("down", "08001"));
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setMapperLocations(new ClassPathResource("mapper/member/MemberPasswordMapper.xml"));
        SqlSessionFactory sessions = factory.getObject();
        MemberPasswordMapper mapper = new SqlSessionTemplate(sessions).getMapper(MemberPasswordMapper.class);

        assertThatThrownBy(() -> mapper.findActive(1))
                .isInstanceOf(DataAccessException.class)
                .isExactlyInstanceOf(org.mybatis.spring.MyBatisSystemException.class)
                .hasRootCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() -> mapper.replacePassword(1, 0, "h", null))
                .isInstanceOf(DataAccessException.class)
                .isExactlyInstanceOf(org.mybatis.spring.MyBatisSystemException.class)
                .hasRootCauseInstanceOf(SQLException.class);
    }

    @Test
    @DisplayName("로그인·인증의 회원 조회도 커넥션 획득 실패는 DataAccessException이다")
    void memberLookupConnectionFailureIsDataAccessException() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("down", "08001"));
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setMapperLocations(new ClassPathResource("mapper/member/MemberMapper.xml"));
        MemberMapper mapper = new SqlSessionTemplate(factory.getObject()).getMapper(MemberMapper.class);

        assertThatThrownBy(() -> mapper.findById(1)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> mapper.findActiveByEmail("a@example.com")).isInstanceOf(DataAccessException.class);
    }
}
