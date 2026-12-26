package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoInput
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.Change
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceChanges
import com.plasurf.adminapi.place.domain.PlaceInvalidException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.input.web.RequestBodyErrors
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * 장소 등록·수정 본문의 해석과 필드별 검사. 근거: plasurf-docs design/api/admin.md "장소 등록·수정 입력과 응답",
 * policies/product-policy.md "공통 입력 기준", "주소 정규화"
 *
 * 형식 오류는 `VALIDATION_FAILED`, 값 오류는 `PLACE_INVALID`다. 여러 필드나 현재 값을 함께 보는 규칙은 `PlaceEditing`이 한다.
 * CONTRACT-GAP(#101): 저장할 수 없는 문자와 소개 길이 밖의 필드별 코드가 계약에 없어 공통 필드 코드에서 골랐다.
 */
internal class PlaceInput {
    private val errors = RequestBodyErrors(::PlaceInvalidException)

    fun throwIfAny() = errors.throwIfAny()

    /** 숫자로 바꾸지 않는다(OpenAPI ContentVersion). */
    fun expectedVersion(node: JsonNode?): String? = errors.string(node)?.let { if (VERSION.matches(it)) it else errors.malformed() }

    /** @param creating 등록이면 이름·좌표·카테고리·대표 카테고리가 필수다 */
    fun changes(
        request: PlaceFieldsRequest,
        creating: Boolean,
    ): PlaceChanges =
        PlaceChanges(
            name = required(request.name, creating, ::name),
            description = text(request.description, "description", DESCRIPTION_MAX_LENGTH),
            roadAddress = address(request.roadAddress, "roadAddress"),
            lotAddress = address(request.lotAddress, "lotAddress"),
            locationDetail = text(request.locationDetail, "locationDetail", LOCATION_DETAIL_MAX_LENGTH),
            position = required(request.position, creating, ::position),
            businessStatus = request.businessStatus?.let(::businessStatus),
            businessStatusSource = businessStatusSource(request.businessStatusSource),
            businessStatusVerifiedAt = nullable(request.businessStatusVerifiedAt) { instant(it, "businessStatusVerifiedAt") },
            openedOn = nullable(request.openedOn) { date(it, "openedOn") },
            openingSource = text(request.openingSource, "openingSource"),
            categoryCodes = required(request.categoryCodes, creating) { categoryCodes(it) },
            primaryCategoryCode = required(request.primaryCategoryCode, creating, ::primaryCategoryCode),
            labelCodes = request.labelCodes?.let { codes(it, "labelCodes") },
        )

    /** 새 사진의 출처는 형식만 검사한다. 사진 업로드를 구현할 때 저장한다. */
    fun photos(
        node: JsonNode?,
        creating: Boolean,
    ): List<PlacePhotoInput>? {
        if (node == null) return null
        if (!node.isArray) return errors.malformed()
        val photos = node.toList().map { photo(it, creating) ?: return null }
        return when {
            photos.size > PHOTO_MAX_COUNT -> errors.invalid("photos", "TOO_LONG")
            photos.toSet().size != photos.size -> errors.invalid("photos", "DUPLICATE")
            else -> photos
        }
    }

    private fun photo(
        node: JsonNode,
        creating: Boolean,
    ): PlacePhotoInput? {
        if (!node.isObject) return errors.malformed()
        val fields = node.propertyNames().asSequence().toSet()
        return when {
            fields == setOf("photoId") && !creating -> {
                errors.uuid(node["photoId"])?.let(PlacePhotoInput::Existing)
            }

            fields == setOf("uploadId") || fields == setOf("uploadId", "source") -> {
                val source = node["source"]
                if (source != null && !source.isNull && storable(errors.string(source) ?: return null, "photos") == null) return null
                errors.uuid(node["uploadId"])?.let(PlacePhotoInput::Upload)
            }

            else -> {
                errors.malformed()
            }
        }
    }

    private fun name(node: JsonNode): String? {
        val name = InputNormalization.text(storable(errors.string(node) ?: return null, "name") ?: return null)
        return name.ifEmpty { errors.invalid("name", "REQUIRED") }
    }

    /** 비울 수 있는 텍스트. 앞뒤 공백 제거와 NFC 정규화 뒤 비면 비우기다. */
    private fun text(
        node: JsonNode?,
        field: String,
        maxLength: Int = Int.MAX_VALUE,
    ): Change<String>? =
        nullable(node) {
            val raw = storable(errors.string(it) ?: return@nullable null, field) ?: return@nullable null
            val text = InputNormalization.text(raw)
            if (InputNormalization.codePointLength(text) > maxLength) return@nullable errors.invalid(field, "TOO_LONG")
            Change(text.ifEmpty { null })
        }

    /**
     * 주소. NFC, 앞뒤 공백 제거에 더해 내부의 연속 공백을 일반 공백 한 칸으로 줄인다.
     *
     * CONTRACT-GAP(#101): 어떤 문자가 공백인지 계약에 없다. 웹에서 복사한 주소에 섞이는 줄바꿈 없는 공백(U+00A0)도 공백으로 본다.
     * 그대로 두면 화면에서는 같아 보이는데 일반 공백으로 검색해 찾지 못한다.
     */
    private fun address(
        node: JsonNode?,
        field: String,
    ): Change<String>? = text(node, field)?.let { Change(it.value?.let(::collapseWhitespace)?.ifEmpty { null }) }

    private fun collapseWhitespace(value: String): String =
        buildString {
            value.forEach { char ->
                if (!Character.isWhitespace(char) && !Character.isSpaceChar(char)) {
                    append(char)
                } else if (!endsWith(' ')) {
                    append(' ')
                }
            }
        }.trim(' ')

    /** 영업 상태의 출처. `null`은 비우기지만, 보낸 문자열에는 공백이 아닌 문자가 있어야 한다. */
    private fun businessStatusSource(node: JsonNode?): Change<String>? {
        val source = text(node, "businessStatusSource")
        if (source != null && source.value == null && node?.isNull == false) return errors.invalid("businessStatusSource", "REQUIRED")
        return source
    }

    private fun position(node: JsonNode): GeoPosition? {
        val latitude = node["latitude"]
        val longitude = node["longitude"]
        if (latitude?.isNumber != true || longitude?.isNumber != true) return errors.malformed()
        // -0.0을 0.0으로 맞춘다. 두 값은 같은 위치인데 비교에서는 달라 버전이 올라간다.
        val position = GeoPosition(latitude.doubleValue() + 0.0, longitude.doubleValue() + 0.0)
        val inRange = position.latitude in -90.0..90.0 && position.longitude in -180.0..180.0
        return if (inRange) position else errors.invalid("position", "UNSUPPORTED_VALUE")
    }

    private fun businessStatus(node: JsonNode): BusinessStatus? {
        val raw = errors.string(node) ?: return null
        return PlaceApiValues.businessStatusOf(raw) ?: errors.invalid("businessStatus", "UNSUPPORTED_VALUE")
    }

    private fun categoryCodes(node: JsonNode): Set<String>? {
        val codes = codes(node, "categoryCodes") ?: return null
        return codes.ifEmpty { errors.invalid("categoryCodes", "REQUIRED") }
    }

    private fun primaryCategoryCode(node: JsonNode): String? {
        val code = errors.string(node) ?: return null
        return if (CLASSIFICATION_CODE.matches(code)) code else errors.invalid("primaryCategoryCode", "INVALID_FORMAT")
    }

    private fun codes(
        node: JsonNode,
        field: String,
    ): Set<String>? {
        if (!node.isArray) return errors.malformed()
        val codes = node.toList().map { errors.string(it) ?: return null }
        return when {
            !codes.all(CLASSIFICATION_CODE::matches) -> errors.invalid(field, "INVALID_FORMAT")
            codes.toSet().size != codes.size -> errors.invalid(field, "DUPLICATE")
            else -> codes.toSet()
        }
    }

    /** DB가 마이크로초로 반올림해 저장하지 않도록 자른다. */
    private fun instant(
        node: JsonNode,
        field: String,
    ): Change<Instant>? {
        val raw = errors.string(node) ?: return null
        val value = parsed { OffsetDateTime.parse(raw).toInstant().truncatedTo(ChronoUnit.MICROS) }
        return if (value != null && value >= MIN_INSTANT) Change(value) else errors.invalid(field, "INVALID_FORMAT")
    }

    private fun date(
        node: JsonNode,
        field: String,
    ): Change<LocalDate>? {
        val raw = errors.string(node) ?: return null
        val value = if (DATE.matches(raw)) parsed { LocalDate.parse(raw) } else null
        return value?.let { Change(it) } ?: errors.invalid(field, "INVALID_FORMAT")
    }

    private fun <T> parsed(parse: () -> T): T? =
        try {
            parse()
        } catch (_: DateTimeParseException) {
            null
        }

    private fun storable(
        raw: String,
        field: String,
    ): String? = if (InputNormalization.hasUnstorableCharacter(raw)) errors.invalid(field, "INVALID_FORMAT") else raw

    /** 등록의 필수 필드. 수정에서 생략하면 `null`(유지)이다. */
    private fun <T> required(
        node: JsonNode?,
        creating: Boolean,
        read: (JsonNode) -> T?,
    ): T? =
        when {
            node != null -> read(node)
            creating -> errors.malformed()
            else -> null
        }

    private fun <T : Any> nullable(
        node: JsonNode?,
        read: (JsonNode) -> Change<T>?,
    ): Change<T>? =
        when {
            node == null -> null
            node.isNull -> Change(null)
            else -> read(node)
        }

    private companion object {
        const val DESCRIPTION_MAX_LENGTH = 500
        const val LOCATION_DETAIL_MAX_LENGTH = 100
        const val PHOTO_MAX_COUNT = 5
        val VERSION = Regex("^[1-9][0-9]*$")

        // 0000년은 ISO 형식이지만 실제 날짜가 아니다.
        val DATE = Regex("^(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}$")
        val MIN_INSTANT: Instant = Instant.parse("0001-01-01T00:00:00Z")
    }
}

/** 카테고리·레이블 코드 형식. 근거: plasurf-docs design/api/admin.md "분류 코드 형식과 오류" */
internal val CLASSIFICATION_CODE = Regex("^[a-z][a-z0-9_]{1,31}$")
