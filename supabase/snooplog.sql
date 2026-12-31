-- Snooplog cloud: logcat sessions uploaded from the watch, read by the web viewer.
-- Lives in Daniel's existing Supabase project "graphite" (ref ysybxhlsmilfhhdjgtbo), fully isolated:
--   * tables in their own schema `snooplog` (not exposed by the API, RLS on, no policies, no grants)
--   * the only way in is the SECURITY DEFINER functions public.snooplog_* below, each of which needs the
--     sync code. The server stores only sha256(code), never the code itself.
-- No user accounts. Safe to re-run (idempotent).

create schema if not exists snooplog;
revoke all on schema snooplog from public;
revoke all on schema snooplog from anon, authenticated;

create table if not exists snooplog.sessions (
  owner       bytea       not null,                 -- sha256 of the normalized sync code
  id          uuid        not null,
  title       text        not null default '',
  device      text        not null default '',
  kind        text        not null default 'snapshot', -- 'live' | 'snapshot'
  filters     text        not null default '',
  started_at  timestamptz not null default now(),
  ended_at    timestamptz,
  line_count  integer     not null default 0,
  chunk_count integer     not null default 0,        -- chunks the watch says the session has
  bytes       bigint      not null default 0,        -- bytes stored so far (sum of chunks)
  complete    boolean     not null default false,    -- watch finished uploading every chunk
  created_at  timestamptz not null default now(),
  updated_at  timestamptz not null default now(),
  primary key (owner, id)
);

create table if not exists snooplog.chunks (
  owner      bytea       not null,
  session_id uuid        not null,
  seq        integer     not null,
  body       text        not null,
  bytes      integer     not null,
  created_at timestamptz not null default now(),
  primary key (owner, session_id, seq),
  foreign key (owner, session_id) references snooplog.sessions (owner, id) on delete cascade
);

create index if not exists sessions_updated_idx on snooplog.sessions (updated_at);

alter table snooplog.sessions enable row level security;
alter table snooplog.chunks   enable row level security;
revoke all on all tables in schema snooplog from public, anon, authenticated;

-- ---------------------------------------------------------------- limits
-- chunk body   <= 256 KiB      (the watch sends ~192 KiB)
-- session      <= 16 MiB
-- per code     <= 64 MiB and <= 300 sessions
-- all codes    <= 300 MiB      (keeps the free project far from its 500 MB)
-- kept for 30 days after the session was last touched

create or replace function snooplog.key(p_code text) returns bytea
language plpgsql immutable set search_path = '' as $$
declare c text := upper(regexp_replace(coalesce(p_code, ''), '[^A-Za-z0-9]', '', 'g'));
begin
  if length(c) < 12 or length(c) > 64 then
    raise exception 'snooplog: bad sync code' using errcode = '22023';
  end if;
  return sha256(convert_to('snooplog:' || c, 'UTF8'));
end $$;

create or replace function snooplog.purge() returns integer
language plpgsql set search_path = '' as $$
declare n integer;
begin
  delete from snooplog.sessions where updated_at < now() - interval '30 days';
  get diagnostics n = row_count;
  return n;
end $$;

create or replace function snooplog.session_json(s snooplog.sessions) returns jsonb
language sql stable set search_path = '' as $$
  select jsonb_build_object(
    'id', s.id, 'title', s.title, 'device', s.device, 'kind', s.kind, 'filters', s.filters,
    'started_at', s.started_at, 'ended_at', s.ended_at, 'line_count', s.line_count,
    'chunk_count', s.chunk_count, 'bytes', s.bytes, 'complete', s.complete,
    'created_at', s.created_at, 'updated_at', s.updated_at,
    'expires_at', s.updated_at + interval '30 days',
    'chunks_stored', (select count(*) from snooplog.chunks c where c.owner = s.owner and c.session_id = s.id))
$$;

-- ---------------------------------------------------------------- API (anon may call these)

-- Create or update a session's details. Call before its chunks.
create or replace function public.snooplog_save_session(
  p_code text, p_id uuid, p_title text default '', p_device text default '', p_kind text default 'snapshot',
  p_filters text default '', p_started_at timestamptz default now(), p_ended_at timestamptz default null,
  p_line_count integer default 0, p_chunk_count integer default 0, p_complete boolean default false)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code); s snooplog.sessions; n integer;
begin
  perform snooplog.purge();
  if not exists (select 1 from snooplog.sessions where owner = k and id = p_id) then
    select count(*) into n from snooplog.sessions where owner = k;
    if n >= 300 then raise exception 'snooplog: too many sessions (300); delete some' using errcode = '54000'; end if;
  end if;
  insert into snooplog.sessions as t (owner, id, title, device, kind, filters, started_at, ended_at, line_count, chunk_count, complete)
  values (k, p_id, left(coalesce(p_title, ''), 200), left(coalesce(p_device, ''), 120),
          case when p_kind in ('live', 'snapshot') then p_kind else 'snapshot' end,
          left(coalesce(p_filters, ''), 500), coalesce(p_started_at, now()), p_ended_at,
          greatest(coalesce(p_line_count, 0), 0), greatest(least(coalesce(p_chunk_count, 0), 100000), 0), coalesce(p_complete, false))
  on conflict (owner, id) do update set
    title = excluded.title, device = excluded.device, kind = excluded.kind, filters = excluded.filters,
    started_at = excluded.started_at, ended_at = excluded.ended_at, line_count = excluded.line_count,
    chunk_count = excluded.chunk_count, complete = excluded.complete, updated_at = now()
  returning * into s;
  return snooplog.session_json(s);
end $$;

-- Store one chunk (seq 0, 1, 2 ...). Re-sending a seq replaces it, so retries are safe.
create or replace function public.snooplog_put_chunk(p_code text, p_id uuid, p_seq integer, p_body text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code); b integer := octet_length(coalesce(p_body, '')); old integer;
        sess bigint; mine bigint; total bigint;
begin
  if p_seq is null or p_seq < 0 or p_seq > 100000 then raise exception 'snooplog: bad chunk number' using errcode = '22023'; end if;
  if b > 262144 then raise exception 'snooplog: chunk too big (256 KiB max)' using errcode = '54000'; end if;
  if not exists (select 1 from snooplog.sessions where owner = k and id = p_id) then
    raise exception 'snooplog: unknown session' using errcode = 'P0002';
  end if;
  select coalesce((select bytes from snooplog.chunks where owner = k and session_id = p_id and seq = p_seq), 0) into old;
  select bytes into sess from snooplog.sessions where owner = k and id = p_id;
  if sess - old + b > 16777216 then raise exception 'snooplog: session too big (16 MiB max)' using errcode = '54000'; end if;
  select coalesce(sum(bytes), 0) into mine from snooplog.sessions where owner = k;
  if mine - old + b > 67108864 then raise exception 'snooplog: cloud space full for this code (64 MiB); delete old sessions' using errcode = '54000'; end if;
  select coalesce(sum(bytes), 0) into total from snooplog.sessions;
  if total - old + b > 314572800 then raise exception 'snooplog: cloud storage full' using errcode = '54000'; end if;
  insert into snooplog.chunks (owner, session_id, seq, body, bytes) values (k, p_id, p_seq, coalesce(p_body, ''), b)
  on conflict (owner, session_id, seq) do update set body = excluded.body, bytes = excluded.bytes, created_at = now();
  update snooplog.sessions set bytes = bytes - old + b, updated_at = now() where owner = k and id = p_id
  returning bytes into sess;
  return jsonb_build_object('seq', p_seq, 'bytes', b, 'session_bytes', sess);
end $$;

-- Sessions for a code, newest first (no log text).
create or replace function public.snooplog_list(p_code text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code);
begin
  perform snooplog.purge();
  return coalesce((select jsonb_agg(snooplog.session_json(s) order by s.started_at desc)
                   from snooplog.sessions s where s.owner = k), '[]'::jsonb);
end $$;

-- A page of a session's chunks, in order: seq >= p_from, at most p_limit (max 40, about 7.5 MB).
create or replace function public.snooplog_get(p_code text, p_id uuid, p_from integer default 0, p_limit integer default 20)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code); s snooplog.sessions;
begin
  select * into s from snooplog.sessions where owner = k and id = p_id;
  if not found then raise exception 'snooplog: unknown session' using errcode = 'P0002'; end if;
  return jsonb_build_object(
    'session', snooplog.session_json(s),
    'chunks', coalesce((select jsonb_agg(jsonb_build_object('seq', c.seq, 'body', c.body) order by c.seq)
                        from (select seq, body from snooplog.chunks
                              where owner = k and session_id = p_id and seq >= greatest(coalesce(p_from, 0), 0)
                              order by seq limit least(greatest(coalesce(p_limit, 20), 1), 40)) c), '[]'::jsonb));
end $$;

create or replace function public.snooplog_delete(p_code text, p_id uuid)
returns boolean language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code); n integer;
begin
  delete from snooplog.sessions where owner = k and id = p_id;
  get diagnostics n = row_count;
  return n > 0;
end $$;

-- Delete every session for a code (used when the watch makes a new code, or "Delete all" in the viewer).
create or replace function public.snooplog_delete_all(p_code text)
returns integer language plpgsql security definer set search_path = '' as $$
declare k bytea := snooplog.key(p_code); n integer;
begin
  delete from snooplog.sessions where owner = k;
  get diagnostics n = row_count;
  return n;
end $$;

-- Locks: only these entry points, and nothing else, for the API roles.
revoke all on function snooplog.key(text) from public;
revoke all on function snooplog.purge() from public;
revoke all on function snooplog.session_json(snooplog.sessions) from public;
revoke all on function public.snooplog_save_session(text, uuid, text, text, text, text, timestamptz, timestamptz, integer, integer, boolean) from public;
revoke all on function public.snooplog_put_chunk(text, uuid, integer, text) from public;
revoke all on function public.snooplog_list(text) from public;
revoke all on function public.snooplog_get(text, uuid, integer, integer) from public;
revoke all on function public.snooplog_delete(text, uuid) from public;
revoke all on function public.snooplog_delete_all(text) from public;
grant execute on function public.snooplog_save_session(text, uuid, text, text, text, text, timestamptz, timestamptz, integer, integer, boolean) to anon, authenticated;
grant execute on function public.snooplog_put_chunk(text, uuid, integer, text) to anon, authenticated;
grant execute on function public.snooplog_list(text) to anon, authenticated;
grant execute on function public.snooplog_get(text, uuid, integer, integer) to anon, authenticated;
grant execute on function public.snooplog_delete(text, uuid) to anon, authenticated;
grant execute on function public.snooplog_delete_all(text) to anon, authenticated;

-- Daily cleanup too, if pg_cron is available (purge also runs on every list/save, so this is optional).
do $$
begin
  if exists (select 1 from pg_extension where extname = 'pg_cron') then
    perform cron.unschedule(jobid) from cron.job where jobname = 'snooplog-purge';
    perform cron.schedule('snooplog-purge', '17 4 * * *', 'select snooplog.purge()');
  end if;
exception when others then
  raise notice 'snooplog: pg_cron schedule skipped (%)', sqlerrm;
end $$;

notify pgrst, 'reload schema';
