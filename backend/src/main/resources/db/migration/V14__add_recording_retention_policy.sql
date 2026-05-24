alter table if exists recording_asset
    add column if not exists archive_after timestamp with time zone,
    add column if not exists archived_at timestamp with time zone,
    add column if not exists delete_after timestamp with time zone,
    add column if not exists retention_tier varchar(32);

update recording_asset
set archive_after = coalesce(archive_after, created_at + interval '30 days'),
    delete_after = coalesce(delete_after, created_at + interval '395 days'),
    retention_tier = coalesce(
        retention_tier,
        case
            when created_at <= current_timestamp - interval '30 days' then 'ARCHIVED'
            else 'ACTIVE'
        end
    ),
    archived_at = case
        when archived_at is not null then archived_at
        when created_at <= current_timestamp - interval '30 days' then created_at + interval '30 days'
        else null
    end;

alter table if exists recording_asset
    alter column archive_after set not null,
    alter column delete_after set not null,
    alter column retention_tier set not null;

create index if not exists idx_recording_asset_retention_archive_after
    on recording_asset(retention_tier, archive_after);

create index if not exists idx_recording_asset_delete_after
    on recording_asset(delete_after);
