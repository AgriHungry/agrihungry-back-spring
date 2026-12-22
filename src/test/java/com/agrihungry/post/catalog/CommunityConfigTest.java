package com.agrihungry.post.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.CommunityProperties.ItemFixture;
import com.agrihungry.post.config.ImageUrlResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CommunityConfigTest {

    @Test
    @DisplayName("기본 설정에는 품목이 없고 이미지 URL은 만들지 않는다")
    void defaultsAreEmpty() {
        CommunityProperties properties = new CommunityProperties(null, null);
        ConfigItemCatalog catalog = new ConfigItemCatalog(properties);

        assertThat(catalog.find(1)).isEmpty();
        assertThat(catalog.findAll(Set.of(1L, 2L))).isEmpty();
        assertThat(new ImageUrlResolver(properties).url("posts/a.png")).isNull();
    }

    @Test
    @DisplayName("설정한 품목만 알려진 품목이며 목록 조회는 알려진 ID만 돌려준다")
    void knownAndUnknownItems() {
        ConfigItemCatalog catalog = new ConfigItemCatalog(
                new CommunityProperties(List.of(new ItemFixture(7L, " 토마토 "), new ItemFixture(8L, "고추")), null));

        assertThat(catalog.find(7).orElseThrow().name()).isEqualTo("토마토");
        assertThat(catalog.find(9)).isEmpty();
        assertThat(catalog.findAll(Set.of(7L, 9L))).containsOnlyKeys(7L);
    }

    @Test
    @DisplayName("잘못된 품목 설정(비양수·중복·빈 이름)은 기동 시 거부한다")
    void invalidItems() {
        assertThatThrownBy(() -> new CommunityProperties(List.of(new ItemFixture(0L, "a")), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new CommunityProperties(List.of(new ItemFixture(1L, "a"), new ItemFixture(1L, "b")), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CommunityProperties(List.of(new ItemFixture(1L, " ")), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이미지 공개 URL은 설정한 접두어 + 인코딩한 객체 키이고 http(s) 절대 URL만 허용한다")
    void imageUrls() {
        ImageUrlResolver resolver = new ImageUrlResolver(new CommunityProperties(null, "https://img.example.test//"));

        assertThat(resolver.url("posts/a b.png")).isEqualTo("https://img.example.test/posts/a%20b.png");
        assertThat(resolver.url("/posts/x.png")).isEqualTo("https://img.example.test/posts/x.png");
        assertThatThrownBy(() -> new CommunityProperties(null, "ftp://img.example.test"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CommunityProperties(null, "/relative"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("공개 URL 접두어는 호스트가 필수이고 userinfo·query·fragment를 거부한다")
    void baseUrlMustBePublic() {
        for (String bad : List.of(
                "https://user:pw@img.example.test",
                "https://img.example.test?x=1",
                "https://img.example.test/?",
                "https://img.example.test#frag",
                "https:///path")) {
            assertThatThrownBy(() -> new CommunityProperties(null, bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new CommunityProperties(null, "https://cdn.example.test/assets/").imageBaseUrl())
                .isEqualTo("https://cdn.example.test/assets");
    }

    @Test
    @DisplayName("브라우저가 정규화하는 . · .. 조각은 URL을 만들지 않고 정상 중첩 키는 조각별로 인코딩한다")
    void dotSegmentsProduceNoUrl() {
        ImageUrlResolver resolver = new ImageUrlResolver(new CommunityProperties(null, "https://img.example.test"));

        for (String bad : List.of("..", ".", "a/../b", "./a", "a/./b", "a/..", "../secret.png", "")) {
            assertThat(resolver.url(bad)).as(bad).isNull();
        }
        assertThat(resolver.url("posts/2026/a..b.png")).isEqualTo("https://img.example.test/posts/2026/a..b.png");
        assertThat(resolver.url("posts/.hidden/한글 ?#%.png"))
                .isEqualTo("https://img.example.test/posts/.hidden/%ED%95%9C%EA%B8%80%20%3F%23%25.png");
        assertThat(resolver.url("a\\b.png")).isEqualTo("https://img.example.test/a%5Cb.png");
    }
}
