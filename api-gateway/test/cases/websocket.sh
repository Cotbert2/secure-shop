# /ws/stock is routed to the products service unchanged and without forward
# auth (the websocket authenticates in-band, contract 5).

WS=(-H "Connection: Upgrade" -H "Upgrade: websocket" -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==")

assert_routed "/ws/stock -> products without a token" products /ws/stock GET /ws/stock "${WS[@]}"

resp="$(request GET /ws/stock "${WS[@]}" | tr -d '\r')"
if printf '%s\n' "$resp" | grep -qix 'Upgrade: websocket' && printf '%s\n' "$resp" | grep -qix 'Connection: Upgrade'; then
  _ok "/ws/stock passes the Upgrade and Connection headers through"
else
  _fail "/ws/stock passes the Upgrade and Connection headers through" "backend saw: $(printf '%s\n' "$resp" | grep -iE '^(upgrade|connection):' | tr '\n' ' ')"
fi

assert_routed "/ws/stock with an Origin header -> products" products /ws/stock GET /ws/stock "${WS[@]}" -H "Origin: http://localhost:3000"
assert_routed "/ws/stock without upgrade headers -> products" products /ws/stock GET /ws/stock
assert_routed "/ws/other still falls to the frontend" frontend /ws/other GET /ws/other
