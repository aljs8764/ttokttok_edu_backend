-- DASH-013 이탈 위험 판정 기준의 기관별 설정. 행이 없으면 기본값(코드의 ChurnPolicy).
create table institution_churn_policy (
    institution_id   uuid primary key references institution (id),
    -- 볼 징후 (쉼표로 구분: ABSENCE_UP,UNREAD,COUNSEL_WITHDRAW,OVERDUE,PAUSED_BEFORE)
    reasons          varchar(200) not null,
    threshold        int          not null check (threshold between 15 and 100),
    min_absences     int          not null check (min_absences between 1 and 10),
    absence_rise_pct int          not null check (absence_rise_pct between 5 and 100),
    unread_pct       int          not null check (unread_pct between 10 and 100),
    updated_by       uuid         not null references app_user (id),
    updated_at       timestamptz  not null
);
