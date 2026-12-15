package com.plasurf.adminapi.dashboard.application.port.outbound

/** 홈 요약의 장소 집계. 근거: plasurf-docs design/data-model.md `moderation_actions` "관리자 홈 집계" */
interface CountPlacesPort {
    /** `places.business_status = 'TEMPORARILY_CLOSED'`인 장소 수. */
    suspend fun countTemporarilyClosed(): Long
}
