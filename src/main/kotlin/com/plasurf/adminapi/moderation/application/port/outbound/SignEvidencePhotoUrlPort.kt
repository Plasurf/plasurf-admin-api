package com.plasurf.adminapi.moderation.application.port.outbound

import com.plasurf.adminapi.moderation.domain.SnapshotPhoto

/**
 * 신고 증빙 사진의 열람용 서명 URL 발급. 유효시간은 발급부터 2분이다.
 * 근거: plasurf-docs design/data-lifecycle.md "열람과 서명 URL"
 */
interface SignEvidencePhotoUrlPort {
    /** 신고 때 저장한 사본만 여는 URL. 발급하지 못하면 예외를 던진다. */
    suspend fun urlOf(photo: SnapshotPhoto): String
}
