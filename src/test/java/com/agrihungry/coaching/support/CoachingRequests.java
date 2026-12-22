package com.agrihungry.coaching.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

/** AI-2 multipart 호출. */
public record CoachingRequests(MockMvc mockMvc) {

    public ResultActions photo(String token, byte[] image, String regionCode) throws Exception {
        return send(token, image, regionCode == null ? Map.of() : Map.of("regionCode", regionCode));
    }

    public ResultActions confirm(String token, String confirmToken, String crop, String regionCode) throws Exception {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("confirmToken", confirmToken);
        fields.put("crop", crop);
        if (regionCode != null) {
            fields.put("regionCode", regionCode);
        }
        return send(token, null, fields);
    }

    public ResultActions send(String token, byte[] image, Map<String, String> fields) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/v1/ai/crop-coaching");
        if (image != null) {
            request.file(new MockMultipartFile("image", "photo.jpg", "image/jpeg", image));
        }
        fields.forEach(request::param);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }
}
