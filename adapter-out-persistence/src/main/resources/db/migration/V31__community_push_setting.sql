-- COM-009 커뮤니티 댓글·답글 푸시를 사용자가 끌 수 있게 (기본 켜짐)
alter table community_member add column push_enabled boolean not null default true;
