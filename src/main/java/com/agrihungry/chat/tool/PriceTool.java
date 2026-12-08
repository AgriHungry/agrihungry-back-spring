package com.agrihungry.chat.tool;

import com.agrihungry.ai.tool.AiTool;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 가격 도구. 자기 결과에서 화면에 보일 근거를 만든다. 회원 데이터를 쓰지 않는다. */
public interface PriceTool extends AiTool {

    /** 지역을 지정해 부르는 도구인가. 차트 링크를 고를 때 쓴다. */
    boolean regionSpecified();

    /** 이 도구의 실행 결과에서 만든 근거. 오류 결과면 비어 있다. */
    List<Evidence> evidence(JsonNode result);
}
