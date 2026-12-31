"""Tests supabase/snooplog.sql on a local Postgres 15 (port 54329), acting as the anon role like the API does."""
import psycopg2, uuid, sys
SQL = open(__file__.replace('test_sql.py', 'snooplog.sql')).read()
c = psycopg2.connect(host='/tmp', port=54329, user='postgres', dbname='postgres'); c.autocommit = True
cur = c.cursor()
cur.execute("drop schema if exists snooplog cascade")
for r in ('anon', 'authenticated'):
    cur.execute(f"do $$ begin create role {r} nologin; exception when duplicate_object then null; end $$")
cur.execute(SQL); cur.execute(SQL)  # idempotent
def anon(q, *a):
    cur.execute("set role anon")
    try:
        cur.execute(q, a); return cur.fetchone()[0]
    finally:
        cur.execute("reset role")
def fails(q, *a, msg=''):
    try: anon(q, *a)
    except psycopg2.Error as e:
        assert msg in str(e), str(e); return
    raise AssertionError('expected failure: ' + q)
CODE = 'ABCD-EFGH-JKMN'; OTHER = 'ZZZZ-ZZZZ-ZZZ2'
sid = str(uuid.uuid4())
s = anon("select snooplog_save_session(%s, %s, 'Grab 500', 'Galaxy Watch4', 'snapshot', 'I+', now(), now(), 3, 2, false)", CODE, sid)
assert s['title'] == 'Grab 500' and s['chunks_stored'] == 0
anon("select snooplog_put_chunk(%s, %s, 1, %s)", CODE, sid, 'line2\nline3\n')
r = anon("select snooplog_put_chunk(%s, %s, 0, %s)", CODE, sid, 'line1\n')
assert r['session_bytes'] == 18, r
anon("select snooplog_put_chunk(%s, %s, 0, %s)", CODE, sid, 'LINE1\n')  # retry replaces
lst = anon("select snooplog_list(%s)", 'abcd efgh jkmn')   # normalization: case/spaces
assert len(lst) == 1 and lst[0]['bytes'] == 18 and lst[0]['chunks_stored'] == 2, lst
g = anon("select snooplog_get(%s, %s, 0, 20)", CODE, sid)
assert ''.join(x['body'] for x in g['chunks']) == 'LINE1\nline2\nline3\n'
assert anon("select snooplog_list(%s)", OTHER) == []                     # other code sees nothing
fails("select snooplog_get(%s, %s)", OTHER, sid, msg='unknown session')
fails("select snooplog_put_chunk(%s, %s, 5, 'x')", OTHER, sid, msg='unknown session')
fails("select snooplog_list(%s)", 'short', msg='bad sync code')
fails("select snooplog_put_chunk(%s, %s, 2, %s)", CODE, sid, 'x' * 262145, msg='too big')
fails("select count(*) from snooplog.sessions", msg='permission denied')  # no direct table access
fails("select snooplog.purge()", msg='permission denied')
# 16 MiB session cap
sid2 = str(uuid.uuid4()); anon("select snooplog_save_session(%s, %s)", CODE, sid2)
big = 'y' * 262144
for i in range(64): anon("select snooplog_put_chunk(%s, %s, %s, %s)", CODE, sid2, i, big)
fails("select snooplog_put_chunk(%s, %s, 64, 'z')", CODE, sid2, msg='session too big')
# expiry after 30 days
cur.execute("update snooplog.sessions set updated_at = now() - interval '31 days' where id = %s", (sid2,))
assert len(anon("select snooplog_list(%s)", CODE)) == 1
cur.execute("select count(*) from snooplog.chunks where session_id = %s", (sid2,)); assert cur.fetchone()[0] == 0
assert anon("select snooplog_delete(%s, %s)", OTHER, sid) is False      # can't delete someone else's
assert anon("select snooplog_delete(%s, %s)", CODE, sid) is True
assert anon("select snooplog_list(%s)", CODE) == []
anon("select snooplog_save_session(%s, %s)", CODE, sid)
assert anon("select snooplog_delete_all(%s)", CODE) == 1
cur.execute("select count(*) from snooplog.sessions"); assert cur.fetchone()[0] == 0
print('SQL OK: all checks passed')
