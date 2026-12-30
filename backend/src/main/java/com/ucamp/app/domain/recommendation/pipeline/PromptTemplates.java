package com.ucamp.app.domain.recommendation.pipeline;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;

// [학습] ========== 학습 13/49 · 3부 성분 고르기 ③ (입력을 모아 글로 바꾸고 LLM에 보내기) ==========
// [학습] [역할] resources/prompts/ 아래 txt 파일을 읽고 {{이름}} 빈칸을 값으로 채운다.
// [학습] [같이 열어 볼 파일] txt에 주석을 달면 그대로 LLM에 전송되므로 설명을 여기에 적는다.
// [학습]   v4/system.txt     : ③ LLM의 역할과 규칙. "용량은 쓰지 마라", "성분 코드만 써라"가 핵심
// [학습]   v4/user.txt       : ③ 사용자 정보가 들어갈 틀
// [학습]   v4/banned.txt     : 준비 단계의 "다음 성분은 추천하지 마라" 틀
// [학습]   common/repair.txt : ④ 검증 실패 이유를 붙이는 재요청 틀
// [학습]   pq/system.txt     : ② 질문 만들기 규칙. 선택지의 kind(상태 태그) 뜻이 적혀 있다
// [학습]   pq/user.txt       : ② 이번 주제·깊이·목적이 들어갈 틀
// [학습]   pq/repair.txt     : ② 질문 재요청 틀
// [학습] [다음] 학습 14 RecommendationOutputSchema
// src/main/resources/prompts/{버전}/ 아래 템플릿 파일을 읽어 캐시한다. {{key}}를 값으로 바꾼다
@Component
public class PromptTemplates {
    // [학습] 한 번 읽은 파일 내용을 기억해 둔다. 여러 요청이 동시에 와도 안전한 ConcurrentHashMap을 쓴다.
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    // [학습] 파일 내용 그대로 읽기. 처음 한 번만 실제 파일을 읽는다.
    // [학습] 윈도우 줄바꿈(\r\n)을 \n으로 통일해서 어느 PC에서든 같은 프롬프트가 나가게 한다.
    public String load(String path) {
        return cache.computeIfAbsent(path, p -> {
            try {
                return new ClassPathResource("prompts/" + p).getContentAsString(StandardCharsets.UTF_8)
                        .replace("\r\n", "\n").strip();
            } catch (IOException e) {
                throw new UncheckedIOException("prompt template not found: " + p, e);
            }
        });
    }

    // [학습] 읽은 뒤 빈칸 채우기. 예: render("v4/user.txt", {"input": "..."}) → {{input}} 자리에 값이 들어간다.
    public String render(String path, Map<String, String> values) {
        String text = load(path);
        for (Map.Entry<String, String> e : values.entrySet()) {
            text = text.replace("{{" + e.getKey() + "}}", e.getValue());
        }
        return text;
    }

    // [학습] 문장 목록을 "- 항목" 여러 줄로 바꾼다.
    /** 프롬프트에 넣는 "- 항목" 목록 (한 줄에 하나) */
    public static String bulletList(Collection<String> lines) {
        return lines.stream().map(l -> "- " + l).collect(Collectors.joining("\n"));
    }
}
