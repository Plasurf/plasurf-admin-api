package com.plasurf.adminapi.shared.mail

/**
 * 메일 지표. 라벨 값을 enum으로만 받아 이메일, IP, ID가 라벨에 들어갈 길이 없게 한다.
 * 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
 */
interface MailMetricsPort {
    /** 발송 접수 결과가 정해진 때 */
    fun sent(
        purpose: MailPurpose,
        status: MailDeliveryStatus,
    )

    /** 이 서비스의 요청 한도로 발송 요청을 하지 않은 때 */
    fun rateLimited(purpose: MailPurpose)

    /** 발송 서비스가 한도 초과로 거절한 때. 그 발송은 [sent]에도 [MailDeliveryStatus.FAILED]로 센다. */
    fun providerLimitExceeded(
        purpose: MailPurpose,
        limit: MailProviderLimit,
    )
}

/** 메일의 용도. 지표의 `purpose` 라벨 값이다. */
enum class MailPurpose {
    // CONTRACT-GAP(#139): 관리자 메일의 용도 값이 정해져 있지 않다. PASSWORD_RESET은 회원 API와 같은 값이다.
    INVITATION,
    PASSWORD_RESET,
}

/** 발송 서비스의 한도 종류. 지표의 `limit_type` 라벨 값이다. */
enum class MailProviderLimit {
    REQUEST_RATE,
    DAILY_QUOTA,
    MONTHLY_QUOTA,
}
