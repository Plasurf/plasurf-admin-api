package com.plasurf.adminapi.shared.web

import org.springframework.http.CacheControl

/**
 * 관리자 응답을 브라우저와 중간 캐시에 남기지 않는 `Cache-Control: private, no-store`. 모든 컨트롤러와 오류 응답이 쓴다.
 *
 * [CacheControl]은 가변이라 읽을 때마다 새로 만든다. 한 곳에서 옵션을 더해도 다른 응답의 헤더가 바뀌지 않는다.
 */
val PRIVATE_NO_STORE: CacheControl
    get() = CacheControl.noStore().cachePrivate()
