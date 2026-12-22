package com.agrihungry.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.config.PostImageProperties;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.ImageUrlResolver;
import com.agrihungry.post.config.PostImageUrls;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 앱 전달 설정과 프로필·레거시 게시글 이미지 URL 규칙(SCRUM-32). */
class ProfileImageUrlsTest {

    private static final String API = "https://api.example.test";
    private static final String OLD = "https://pub-0000.r2.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final String KEY = "profile-images/7/" + FILE;

    private static ProfileImageUrls urls(String deliveryBase, String publicBase) {
        return new ProfileImageUrls(
                new ImageDeliveryProperties(deliveryBase), new CommunityProperties(List.of(), publicBase));
    }

    @Test
    @DisplayName("전달이 꺼져 있으면 기존 동작: 업로드는 공개 접두어, 읽기는 저장 URL 그대로, 앱 경로는 어떤 파일도 열지 않는다")
    void disabledKeepsExistingBehaviour() {
        ProfileImageUrls urls = urls(null, OLD);
        assertThat(urls.forUpload(7, KEY)).isEqualTo(OLD + "/" + KEY);
        assertThat(urls.read(7, KEY, OLD + "/" + KEY)).isEqualTo(OLD + "/" + KEY);
        assertThat(urls.deliverableKey(7, FILE)).isEmpty();
        assertThat(urls(null, null).forUpload(7, KEY)).isNull();
    }

    @Test
    @DisplayName("전달이 켜지면 서비스 소유 키는 저장된 과거 공개 URL 대신 앱 URL로 읽고, 키가 없거나 소유 형식이 아니면 저장 URL을 보존한다")
    void enabledRewritesOwnedKeysOnly() {
        ProfileImageUrls urls = urls(API + "/", null);
        String app = API + "/api/v1/profile-images/7/" + FILE;
        assertThat(urls.forUpload(7, KEY)).isEqualTo(app);
        assertThat(urls.read(7, KEY, OLD + "/" + KEY)).isEqualTo(app);

        String external = "https://social.example.test/me.png";
        assertThat(urls.read(7, null, external)).isEqualTo(external);
        assertThat(urls.read(7, null, null)).isNull();
        // 다른 회원 접두어·게시글 키·형식이 다른 키는 앱 URL로 바꾸지 않는다.
        for (String foreign : new String[] {
            "profile-images/8/" + FILE, "post-images/" + FILE, "profile-images/7/legacy.png", "profile-images/7/"
        }) {
            assertThat(urls.read(7, foreign, external)).as(foreign).isEqualTo(external);
            assertThat(urls.forUpload(7, foreign)).as(foreign).isNull();
        }
    }

    @Test
    @DisplayName("앱 경로의 파일명은 서버가 만드는 UUID 파일명만 그 회원의 접두어 아래 키로 바꾼다")
    void deliverableKeyIsConfinedToOwnedPrefix() {
        ProfileImageUrls urls = urls(API, null);
        assertThat(urls.deliverableKey(7, FILE)).hasValue(KEY);
        for (String bad : new String[] {
            "",
            "..",
            "../8/" + FILE,
            "8/" + FILE,
            "..\\" + FILE,
            FILE.toUpperCase(),
            FILE + "/x",
            FILE.replace(".png", ".svg"),
            "me.png"
        }) {
            assertThat(urls.deliverableKey(7, bad)).as(bad).isEmpty();
        }
    }

    @Test
    @DisplayName("전달 origin은 경로 없는 http(s) origin이어야 하고 공개 접두어와 함께 설정하면 거부한다")
    void configurationIsFailClosed() {
        assertThat(new ImageDeliveryProperties(" ").enabled()).isFalse();
        assertThat(new ImageDeliveryProperties(API + "//").baseUrl()).isEqualTo(API);
        for (String bad : new String[] {
            "api.example.test", "ftp://api.example.test", API + "/api", "https://u:p@api.example.test", API + "?a=1"
        }) {
            assertThatThrownBy(() -> new ImageDeliveryProperties(bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("app.image-delivery.base-url");
        }
        assertThatThrownBy(() -> urls(API, OLD)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("레거시 게시글 이미지 URL은 전달이 켜지면 객체 키를 담지 않는 content 경로가 되고, 꺼지면 기존 공개 URL이다")
    void legacyPostImageUrl() {
        ImageUrlResolver publicUrls = new ImageUrlResolver(new CommunityProperties(List.of(), OLD));
        PostImageProperties post = new PostImageProperties(null, null, null, null, null);
        assertThat(new PostImageUrls(publicUrls, post, new ImageDeliveryProperties(null))
                        .url(5, "LEGACY_PUBLIC", "posts/a.png"))
                .isEqualTo(OLD + "/posts/a.png");
        assertThat(new PostImageUrls(
                                new ImageUrlResolver(new CommunityProperties(List.of(), null)),
                                post,
                                new ImageDeliveryProperties(API))
                        .url(5, "LEGACY_PUBLIC", "posts/a.png"))
                .isEqualTo(API + "/api/v1/post-images/5/content");
    }
}
