package com.lwg.challenge.controller.challenge.dto

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import com.lwg.challenge.controller.common.exception.UserFacingJsonException

/**
 * [CreateChallengeBody.betPoint] 전용 엄격 deserializer (point-bet P19, 계약 §2 에러 표).
 *
 * 통과: **정수 JSON number 이고 Long 범위 안**(`VALUE_NUMBER_INT` ∧ numberType INT/LONG) 뿐이다.
 * null·키 누락은 이 deserializer 를 타지 않는다(Jackson 이 null 로 채운다) — 내기 종류별 필수 여부는 service 가 본다.
 *
 * 거부(700 `걸 포인트는 정수로 입력해주세요`): `1.5`, `10000.0`(소수점 표기), `"10000"`(문자열), `true`,
 * Long 범위 밖(`9223372036854775808` — BIG_INTEGER), 배열·객체.
 *
 * ## 🔴 왜 필드 전용인가
 *
 * 기본 Long deserializer 는 `10000.0` → 10000, `"10000"` → 10000 으로 **조용히 바꾸고**, `1.5` 는 1 로 자른다
 * (전역 coercion 설정). 전역 Jackson 설정을 바꾸면 다른 모든 요청 본문의 동작이 같이 바뀌므로 여기서만 막는다.
 * 본문 형식 검사 단계라 service 의 어떤 검사보다 먼저 걸리고, 챌린지 생성·잔액 차감에 도달하지 않는다.
 */
class StrictBetPointDeserializer : StdDeserializer<Long>(Long::class.javaObjectType) {

    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Long {
        val isLongInt = p.currentToken() == JsonToken.VALUE_NUMBER_INT &&
            p.numberType in LONG_RANGE_TYPES
        if (!isLongInt) throw UserFacingJsonException(p, MSG_BET_POINT_NOT_INTEGER)
        return p.longValue
    }

    companion object {
        const val MSG_BET_POINT_NOT_INTEGER = "걸 포인트는 정수로 입력해주세요"
        private val LONG_RANGE_TYPES = setOf(JsonParser.NumberType.INT, JsonParser.NumberType.LONG)
    }
}
