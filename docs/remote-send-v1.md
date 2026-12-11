# Remote Send v1

Android initiates one action on a paired Desktop Mods receiver. Use HTTPS, UTF-8 JSON for control and binary request bodies for chunks. IDs are lowercase canonical UUIDv4 strings. JSON fields are snake_case. HTTP errors use the appropriate status and may include a JSON `error` string. A successful mutation returns JSON. A revoked or expired pair returns HTTP 401. Limit plaintext to 1,073,741,824 bytes per transfer.

## Enrollment and independent credentials

A local desktop invitation is base64url without padding of UTF-8 JSON
`{"version":1,"url":"https://receiver.example","pair_id":"<uuid>","token":"<sender bearer>","key":"<32 random bytes base64url>","expires_at":<epoch seconds>}`.
A QR can contain the same string. The receiver generates the content key and keeps
it off the relay. Android stores it separately from its normal settings. Accept the
invitation before expiry, then claim it over the selected route. Retain valid
credentials until removed or revoked. Invitations expire after five minutes.

The relay operator generates a one-use receiver enrollment token locally.
`POST /v1/enroll` with that bearer and `{"name":"..."}` returns
`{"receiver_id":"<uuid>","token":"<receiver bearer>"}`.
`POST /v1/pairs` with the receiver bearer creates a pair and returns
`{"pair_id":"<uuid>","token":"<sender bearer>","expires_at":<epoch seconds>}`.
A direct receiver issues the same credentials locally. Senders call
`POST /v1/claim` with their bearer and an empty JSON object. Claim may return
success again for the same already-active token so a lost response can be retried.
`GET /v1/pairs` permits a receiver to list its pairs and
`DELETE /v1/pairs/{pair_id}` revokes one pair, including queued transfers.

## Delivery

The desktop describes its current interactive session with
`POST /v1/presence`, receiver bearer, JSON
`{"session":"<uuid>","folders":["Downloads"]}`. Refresh every 15 seconds.
A session is valid for 45 seconds. After a lock or session exit, send
`{"session":null,"folders":[...]}`. Rotate the ID at each interactive start
or unlock. Folders are aliases owned and resolved by the receiver, never paths.
`GET /v1/capabilities` with a sender bearer returns
`{"name":"...","online":true,"session":"<uuid or null>","folders":[...]}`.
An offline relay can still accept copy and save jobs. Direct Tailnet is live only.

`POST /v1/transfers` sender bearer, JSON
`{"id":"<uuid>","action":"copy|paste|save","bytes":123,"manifest":"<base64url ciphertext with tag>","paste_session":null}`.
For paste, include the current session ID. Concatenate the ordered item byte
streams without separators. Encrypt the manifest once and the concatenated
plaintext in chunks of 4 MiB, except the final chunk, which can be shorter.
The UTF-8 JSON manifest is
`{"id":"<uuid>","action":"copy|paste|save","folder":null,"items":[{"kind":"text|image|file","name":"Example.txt","mime":"text/plain","bytes":123,"sha256":"<lowercase hex>"}]}`.
Save supplies a folder alias. The receiver verifies outer fields against the
authenticated manifest and all lengths and digests before performing the action.

HKDF-SHA256 uses the 32-byte pair key as IKM, the 16 UUID bytes as salt, and ASCII
`remote-send/v1/payload` as info to obtain a 32-byte AES-GCM key. Nonce is the
index encoded as an unsigned big-endian 96-bit integer. Manifest uses index 0
and chunks use 1 onward. Empty AAD, append the 16-byte tag. Ciphertexts are
immutable for a transfer ID. Re-read a staged ciphertext, not a changed source,
for retries. New content requires a new ID.

- `PUT /v1/transfers/{id}/chunks/{index}` sender bearer uploads raw ciphertext.
  Repeating identical bytes is safe. Different bytes at an existing index fail.
- `GET /v1/transfers/{id}/chunks/{index}` receiver bearer retrieves a committed chunk.
- `GET /v1/transfers/{id}` either authorized bearer retrieves
  `{"id":"…","pair_id":"…","action":"…","bytes":123,"manifest":"…","paste_session":null,"state":"uploading","parts":[1],"signature":null}`.
  Use indexed parts to resume the same transfer.
- `POST /v1/transfers/{id}/complete` sender bearer commits the uploaded parts.
  Copy/save enter `queued` for up to 24 hours. Paste requires the original live
  session and has a 60-second delivery window after commit. Dead sessions expire paste.
- `DELETE /v1/transfers/{id}` sender bearer cancels work still uploading or queued.
- `GET /v1/inbox` receiver bearer returns `{"ids":["…"]}` in commit order,
  including work recorded as received for recovery from a lost acknowledgement.
  `GET /v1/events` is a receiver-authenticated WebSocket giving
  `{"changed":true}` hints. On connect, hint, or polling timer, read inbox.
  Use the same HTTP upload and download APIs with either discovery mode.
- `POST /v1/transfers/{id}/result` receiver bearer, JSON
  `{"state":"received|copied|saved|paste_requested|failed|outcome_unknown","signature":"<base64url HMAC>"}`.
  Use a 32-byte HMAC-SHA256 key derived with the same HKDF salt and
  `remote-send/v1/result` info. Sign UTF-8 transfer ID, one LF, then state.
  Journal the ID before a local side effect. A crash after starting paste leaves
  outcome unknown. Retry an acknowledgement without issuing another paste.

Transport reports uploading/queued/expired/canceled as unsigned. Require the
signature to display a receiver outcome. Session loss ends paste eligibility,
including after download. The receiver publishes one clipboard write, single
paste chord, or completed file save per transfer. Clipboard caches and folder
names are local. Scope tokens to one sender pair or receiver, and avoid logging
credentials or payloads.

## Relay delivery preference

A sender selects `auto`, `websocket`, or `polling` for its pair via
`POST /v1/delivery` with `{"mode":"polling"}`. Pair listings include `mode`.
Relay capabilities include `"can_queue":true`. Direct servers may omit it.

Receivers read `GET /v1/inbox?mode=websocket` on socket hints (Auto and
WebSocket pairs) and `?mode=forced-polling` on the polling timer while the
socket is active (Polling pairs only). During a socket outage the timer uses
`?mode=polling` (Polling and Auto pairs). Unfiltered inbox reads still return
all eligible transfers. Check the parameterized inbox before delivering;
socket hints contain neither an action nor data.

Desktop Mods can advertise `paste_controls: true` in its capabilities response.
For such a destination the encrypted manifest can carry optional
`select_all_before_paste` and `enter_after_paste` booleans. Both default to
false. Select All targets the current remote cursor immediately before paste.
Enter follows a single text paste, under the same unlocked desktop session.
Android Mods exposes these controls in Remote Send dictation. The paste
receipt records shortcut dispatch. KDE checks the clipboard's text against
the transferred text before dispatching the shortcut.
