-- COM-007 커뮤니티 금칙어: 코드에 있던 목록을 옮겨 운영사가 배포 없이 더하고 뺀다.
-- word 는 비교할 때와 같은 모양(소문자, 띄어쓰기·기호 제거)으로 저장한다. created_by 가 없으면 기본 목록.
create table community_banned_word (
    word       varchar(50) primary key,
    created_by uuid references app_user (id),
    created_at timestamptz not null
);
insert into community_banned_word (word, created_at)
select w, now()
  from unnest(array['씨발', '시발', 'ㅅㅂ', '병신', 'ㅂㅅ', '개새끼', '새끼야', '좆', '니애미', '느금마', '애미뒤', '창녀', 'fuck', 'shit']) as w;
