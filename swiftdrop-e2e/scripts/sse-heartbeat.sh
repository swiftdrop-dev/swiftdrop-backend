#!/usr/bin/env bash
# Measures SSE heartbeat gaps on the tracking and notification streams.
#   scripts/sse-heartbeat.sh [seconds]   (default 75; must exceed the 60 s ALB idle timeout)
# Uses the local dev seed customer; books one parcel tagged e2e-<run>- for the tracking stream.
set -uo pipefail
B="${BASE_URL:-http://localhost:15173}"; DUR="${1:-75}"; RUN="e2e-$(date -u +%Y%m%d%H%M%S)"
TOK=$(curl -s -H 'content-type: application/json' -d '{"email":"customer@demo.com","password":"demo1234"}' "$B/api/v1/auth/login" | jq -r '.accessToken // .token')
BODY=$(jq -nc --arg n "$RUN-sse-recipient" '{recipientName:$n,recipientPhone:"0771234567",recipientAddress:"12 Temple Rd, Kandy",pickupAddress:"45 Galle Rd, Colombo 03",description:"e2e SSE heartbeat parcel",weightKg:2.5,parcelSize:"M",fragile:false,paymentMethod:"CASH",fromZoneCode:"ZONE_WP_COLOMBO",toZoneCode:"ZONE_CP_KANDY",deliveryType:"STANDARD",senderName:"Demo Customer",senderPhone:"0711234567"}')
TN=$(curl -s -H "Authorization: Bearer $TOK" -H 'content-type: application/json' -d "$BODY" "$B/api/v1/parcels" | jq -r '.trackingNumber // .data.trackingNumber')
echo "booked $TN (tag $RUN)"
measure() {  # name, curl args...
  local name=$1; shift
  local t0; t0=$(date +%s.%N)
  timeout "$DUR" curl -sN -D "/tmp/sse-$$-$name.h" "$@" 2>/dev/null | while IFS= read -r line; do
    printf '%.1f %s\n' "$(echo "$(date +%s.%N) - $t0" | bc)" "$line"
  done > "/tmp/sse-$$-$name.log"
  local status ctype pings gaps
  status=$(head -1 "/tmp/sse-$$-$name.h" | tr -d '\r'); ctype=$(grep -i '^content-type' "/tmp/sse-$$-$name.h" | tr -d '\r' | cut -d' ' -f2-)
  pings=$(grep -E '^[0-9.]+ :' "/tmp/sse-$$-$name.log" | awk '{print $1}')
  gaps=$(echo "$pings" | awk 'NR==1{p=$1; print "first="$1"s"; next}{printf "gap=%.1fs\n", $1-p; p=$1}' | tr '\n' ' ')
  echo "$name: $status | $ctype | heartbeats=$(echo "$pings" | grep -c .) | $gaps| last line at $(tail -1 "/tmp/sse-$$-$name.log" | cut -d' ' -f1)s | events=$(grep -cE '^[0-9.]+ (event|data):' "/tmp/sse-$$-$name.log")"
  rm -f "/tmp/sse-$$-$name.h" "/tmp/sse-$$-$name.log"
}
measure tracking-public "$B/api/v1/tracking/public/$TN/stream" -H 'Accept: text/event-stream' &
measure tracking-auth "$B/api/v1/tracking/$TN/stream" -H 'Accept: text/event-stream' -H "Authorization: Bearer $TOK" &
measure notifications "$B/api/v1/notifications/stream" -H 'Accept: text/event-stream' -H "Authorization: Bearer $TOK" &
wait
