-- 이름순 목록이 가나다순이 되게 한다.
-- PostgreSQL 공식 이미지의 기본 정렬(en_US.utf8, glibc)은 한글의 순서를 몰라 글자 수가 적은 이름부터 나온다.
-- "C" 는 문자 코드 순서라 한글이 가나다순이고(숫자·영문이 한글보다 앞) 어느 서버에서나 같다.
-- 타입·길이는 그대로이므로 데이터는 바뀌지 않고, 이 열을 쓰는 인덱스만 다시 만들어진다.
alter table institution     alter column name type varchar(100) collate "C";
alter table app_user        alter column name type varchar(50)  collate "C";
alter table classroom       alter column name type varchar(50)  collate "C";
alter table student         alter column name type varchar(50)  collate "C";
alter table child           alter column name type varchar(50)  collate "C";
alter table destination     alter column name type varchar(50)  collate "C";
alter table student_tag     alter column name type varchar(30)  collate "C";
alter table notice_template alter column name type varchar(50)  collate "C";
alter table event_template  alter column name type varchar(50)  collate "C";
alter table shuttle_route   alter column name type varchar(50)  collate "C";
alter table menu_group      alter column name type varchar(50)  collate "C";
