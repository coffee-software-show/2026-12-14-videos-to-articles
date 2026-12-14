alter table video add column upload_date date;
alter table video add column description text;
alter table video add column repository text;
alter table video add column repository_reason text;
alter table video add column matched_at timestamptz;
