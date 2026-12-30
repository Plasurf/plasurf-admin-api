package com.plasurf.adminapi.support

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMetricsPort
import com.plasurf.adminapi.shared.mail.MailProviderLimit
import com.plasurf.adminapi.shared.mail.MailPurpose
import java.util.concurrent.CopyOnWriteArrayList

/** 센 순서대로 "종류 용도 값"을 모으는 메일 지표. */
class RecordingMailMetrics : MailMetricsPort {
    val counted = CopyOnWriteArrayList<String>()

    override fun sent(
        purpose: MailPurpose,
        status: MailDeliveryStatus,
    ) {
        counted += "sent $purpose $status"
    }

    override fun rateLimited(purpose: MailPurpose) {
        counted += "rateLimited $purpose"
    }

    override fun providerLimitExceeded(
        purpose: MailPurpose,
        limit: MailProviderLimit,
    ) {
        counted += "providerLimit $purpose $limit"
    }
}
