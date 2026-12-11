package com.lwg.challenge.controller.common.exception

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.JsonMappingException

/**
 * 요청 본문 **필드 전용 deserializer** 가 "이 필드는 이 문구로 거부한다" 고 던지는 예외.
 *
 * [GlobalExceptionHandler.handleNotReadable] 이 `HttpMessageNotReadableException` 의 cause 체인에서 이 타입을
 * 찾으면 [userMessage] 를 700 으로 내보낸다. 못 찾으면(깨진 JSON·enum 오타 등) 기존 문구 `요청 형식이 올바르지 않습니다`.
 *
 * ## 🔴 왜 [JsonMappingException] 을 상속하나
 *
 * Jackson 은 deserializer 가 던진 `JsonMappingException` 을 경로만 덧붙여 **같은 인스턴스로** 다시 던지고,
 * Spring 의 Jackson 컨버터는 그것을 `HttpMessageNotReadableException` 으로 감싼다. 평범한 RuntimeException 이면
 * `DeserializationFeature.WRAP_EXCEPTIONS` 설정에 따라 감싸이지 않고 그대로 새어 500 이 될 수 있다 —
 * 전역 Jackson 설정에 기대지 않으려고 Jackson 예외 계열로 둔다.
 *
 * [getMessage] 는 Jackson 이 경로를 덧붙인 진단 문구라 사용자에게 내보내지 않는다 — 사용자 문구는 [userMessage] 만.
 */
class UserFacingJsonException(
    parser: JsonParser?,
    val userMessage: String,
) : JsonMappingException(parser, userMessage)
