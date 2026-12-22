-- PAR-002 학부모 알림 센터: 앱 푸시로 보낸 알림을 받는 사람마다 한 행씩 남긴다 (기기가 없어 푸시를 못 받아도 남는다).
-- 제목·본문에 아이 이름이 들어가므로 제목·본문·이동 정보를 outbox 처럼 암호화한 JSON 하나로 둔다. 90일 보관.
-- id 는 발생 시각으로 만든 UUID v7 이라 id 순서 = 시간 순서 (목록 커서로 쓴다)
create table parent_notification (
    id             uuid primary key,
    user_id        uuid        not null references app_user (id),
    institution_id uuid        not null references institution (id),
    type           varchar(30) not null,
    payload_enc    text        not null,
    read_at        timestamptz,
    created_at     timestamptz not null
);
create index ix_parent_notification_user on parent_notification (user_id, id desc);
create index ix_parent_notification_unread on parent_notification (user_id) where read_at is null;
create index ix_parent_notification_created on parent_notification (created_at);
