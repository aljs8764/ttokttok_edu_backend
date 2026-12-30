-- 알림장·행사·앨범 작성의 Idempotency-Key 기록. 응답을 못 받은 앱이 같은 키로 다시 보내도 한 번만 만든다.
-- 재전송은 곧바로 오므로 며칠만 두고 지운다 (외래키 없음)
create table create_request (
    institution_id  uuid         not null,
    user_id         uuid         not null,
    kind            varchar(20)  not null,
    idempotency_key varchar(100) not null,
    result_id       uuid,
    created_at      timestamptz  not null,
    primary key (institution_id, user_id, kind, idempotency_key)
);
create index ix_create_request_created on create_request (created_at);
