package com.plasurf.adminapi.moderation.adapter.outbound.storage

import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import com.plasurf.adminapi.moderation.domain.SnapshotPhoto

/** 증빙 서명 계정을 설정하지 않았을 때 쓴다. 사진이 없는 것처럼 답하면 틀린 정보가 되므로 실패한다. */
class UnavailableEvidencePhotoUrlAdapter : SignEvidencePhotoUrlPort {
    override suspend fun urlOf(photo: SnapshotPhoto): String =
        error("증빙 사진 ${photo.id} 을 열 서명 계정(ADMIN_STORAGE_EVIDENCE_SIGNER_ACCOUNT)이 없다")
}
