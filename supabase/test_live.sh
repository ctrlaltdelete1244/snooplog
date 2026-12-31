#!/usr/bin/env bash
# Smoke test against the live Supabase project with the public key (what the watch and viewer use).
set -euo pipefail
U=https://ysybxhlsmilfhhdjgtbo.supabase.co/rest/v1
K=sb_publishable_egyZtdlzZmDFADY34ob0qw_giJ7cjFC
CODE="TEST$(python3 -c 'import secrets;print("".join(secrets.choice("23456789ABCDEFGHJKMNPQRSTUVWXYZ") for _ in range(10)))')"
SID=$(python3 -c 'import uuid;print(uuid.uuid4())')
rpc() { curl -sS -m 30 "$U/rpc/$1" -H "apikey: $K" -H "content-type: application/json" -d "$2"; echo; }
rpc snooplog_save_session "{\"p_code\":\"$CODE\",\"p_id\":\"$SID\",\"p_title\":\"live test\",\"p_line_count\":2,\"p_chunk_count\":1,\"p_complete\":true}"
rpc snooplog_put_chunk "{\"p_code\":\"$CODE\",\"p_id\":\"$SID\",\"p_seq\":0,\"p_body\":\"12-30 18:00:00.000  1  1 I Test: hello\\n12-30 18:00:00.001  1  1 E Test: world\\n\"}"
rpc snooplog_list "{\"p_code\":\"$CODE\"}"
rpc snooplog_get "{\"p_code\":\"$CODE\",\"p_id\":\"$SID\"}"
echo "direct table read (should fail):"; curl -sS -m 30 "$U/sessions" -H "apikey: $K" -H "Accept-Profile: snooplog"; echo
rpc snooplog_delete "{\"p_code\":\"$CODE\",\"p_id\":\"$SID\"}"
rpc snooplog_list "{\"p_code\":\"$CODE\"}"
