package kr.hs.gsm.hopes.ai

import com.fasterxml.jackson.databind.JsonNode
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.RestClient
import java.util.Base64
import org.springframework.context.annotation.Conditional

/** Google Generative Language REST API 호출 담당 (답변 생성). 임베딩은 [EmbeddingModel]이 로컬에서 처리. */
@Service
@Conditional(GeminiFallbackCondition::class)
class GeminiClient internal constructor(
    private val apiKey: String,
    private val chatModel: String,
    private val maxOutputTokens: Int,
    private val rest: RestClient,
) : AiClient {
    @Autowired
    constructor(
        @Value("\${hopes.ai.gemini-api-key}") apiKey: String,
        @Value("\${hopes.ai.chat-model}") chatModel: String,
        @Value("\${hopes.ai.max-output-tokens:2048}") maxOutputTokens: Int = 2048,
    ) : this(apiKey, chatModel, maxOutputTokens, RestClient.builder()
        .baseUrl("https://generativelanguage.googleapis.com/v1beta")
        .requestFactory(SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(5_000)
            setReadTimeout(60_000)
        })
        .defaultHeader("x-goog-api-key", apiKey)
        .build())

    override val hasKey: Boolean get() = apiKey.isNotBlank() && chatModel.isNotBlank()

    /** 시스템 프롬프트 + 대화 턴(role: "user"|"model", text)으로 답변 텍스트를 생성한다. */
    override fun generate(systemPrompt: String, turns: List<Pair<String, String>>): String =
        generateText(systemPrompt, turns, temperature = 0.1, topP = 0.8, topK = 20, outputTokens = maxOutputTokens)

    override fun generateWithAttachments(systemPrompt: String, turns: List<Pair<String, String>>, attachments: List<AiAttachment>): String =
        generateText(systemPrompt, turns, temperature = 0.1, topP = 0.8, topK = 20, outputTokens = maxOutputTokens, attachments = attachments)

    /** 최근 대화와 현재 질문을 보고 나이스 급식 조회가 필요한지 AI가 판별한다. */
    override fun classifyMealLookup(turns: List<Pair<String, String>>): Boolean {
        val result = generateText(
            MEAL_INTENT_SYSTEM_PROMPT,
            turns,
            temperature = 0.0,
            topP = 1.0,
            topK = 1,
            outputTokens = 8,
        ).trim().trim('`').trim().uppercase()
        return when (result) {
            "MEAL" -> true
            "OTHER" -> false
            else -> throw IllegalStateException("Gemini 급식 의도 판별 응답이 올바르지 않습니다")
        }
    }

    private fun generateText(
        systemPrompt: String,
        turns: List<Pair<String, String>>,
        temperature: Double,
        topP: Double,
        topK: Int,
        outputTokens: Int,
        attachments: List<AiAttachment> = emptyList(),
    ): String {
        val body = mapOf(
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to systemPrompt))),
            "contents" to turns.mapIndexed { index, (role, text) ->
                val parts = mutableListOf<Map<String, Any>>(mapOf("text" to text))
                if (index == turns.lastIndex && role == "user") attachments.forEach {
                    parts += mapOf("text" to it.label)
                    parts += mapOf("inline_data" to mapOf("mime_type" to it.mimeType, "data" to Base64.getEncoder().encodeToString(it.bytes)))
                }
                mapOf("role" to role, "parts" to parts)
            },
            // 낮은 무작위성으로 그럴듯한 세부사항을 덧붙이는 경향을 줄인다.
            "generationConfig" to mapOf(
                "temperature" to temperature,
                "topP" to topP,
                "topK" to topK,
                "maxOutputTokens" to outputTokens,
            ),
        )
        fun request(): JsonNode = rest.post()
            .uri("/models/{model}:generateContent", chatModel)
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .body(JsonNode::class.java)
            ?: throw IllegalStateException("Gemini 응답이 비어 있습니다")

        val response = try {
            request()
        } catch (_: HttpServerErrorException.ServiceUnavailable) {
            // 일시적인 모델 과부하일 때만 재시도한다. 사용자 메시지는 답변 성공 후 저장된다.
            try {
                Thread.sleep(500)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            }
            request()
        }
        val parts = response["candidates"]?.get(0)?.get("content")?.get("parts")
            ?: throw IllegalStateException("Gemini 응답에 후보가 없습니다: ${response.toString().take(300)}")
        val text = parts.mapNotNull { it["text"]?.asText() }.joinToString("")
        if (text.isBlank()) throw IllegalStateException("Gemini가 빈 답변을 반환했습니다")
        return text
    }

    companion object {
        private val MEAL_INTENT_SYSTEM_PROMPT = """
            당신은 학교 챗봇의 요청 분류기입니다. 최근 대화의 맥락과 마지막 사용자 질문을 보고 아래 둘 중 하나만 출력하세요.
            - MEAL: 사용자가 특정 날짜나 상대 날짜의 학교 급식 메뉴를 실제로 조회하려는 요청. 조식·중식·석식, 아침·점심·저녁 메뉴 조회와 급식 대화의 후속 날짜 질문도 포함합니다.
            - OTHER: 급식의 맛·평가·추억·의견, 급식실 위치, 급식 시간·운영 방식, 영양 일반론처럼 나이스 식단 조회가 답이 아닌 질문.
            설명, 문장부호, 마크다운 없이 MEAL 또는 OTHER만 출력하세요.
        """.trimIndent()
    }
}
