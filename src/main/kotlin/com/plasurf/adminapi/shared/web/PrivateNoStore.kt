package com.plasurf.adminapi.shared.web

import org.springframework.http.CacheControl

/** 관리자 응답을 브라우저와 중간 캐시에 남기지 않는 `Cache-Control: private, no-store`. 모든 컨트롤러와 오류 응답이 쓴다. */
val PRIVATE_NO_STORE: CacheControl = CacheControl.noStore().cachePrivate()
