package com.plasurf.adminapi.shared.persistence

/**
 * 유스케이스가 트랜잭션 경계를 여는 포트.
 *
 * 서비스는 이 포트로만 트랜잭션을 열고 Exposed나 R2DBC 타입을 직접 쓰지 않는다 (docs/architecture.md "의존 규칙").
 * [block]이 정상으로 끝나면 커밋하고, 예외를 던지면 롤백한 뒤 그 예외를 다시 던진다. 연결, 잠금, 문장 실행을 기다리다 제한 시간을
 * 넘기면 롤백하고 [com.plasurf.adminapi.shared.error.ServiceUnavailableException]을 던진다.
 *
 * 상태를 확인하고 바꾸는 흐름은 같은 트랜잭션 안에서 대상 행을 잠그고 다시 확인한다. 메일·지오코딩·스토리지 같은
 * 외부 호출은 [block] 밖에서 한다 (REVIEW.md R-05).
 */
interface TransactionPort {
    /** 이미 열린 트랜잭션 안에서 부르면 새 트랜잭션을 만들지 않고 바깥 트랜잭션에 합류한다. */
    suspend fun <T> inTransaction(block: suspend () -> T): T
}
