# Controlled ICY stream

`icy-fixture.py` serves one progressive HTTP audio stream. Each playback
request logs whether the client asked for ICY. It sends a first title, the same
title again, a URL-only update, a second title, an explicit blank, and a third
title, with zero-length metadata blocks in between.

```sh
ffmpeg -i examples/audio-demo/src/main/assets/audio/seletores-de-frequencia.mp3 \
  -map_metadata -1 -b:a 128k -id3v2_version 0 -write_xing 0 /tmp/icy-fixture.mp3
python3 examples/audio-demo/scripts/icy-fixture.py /tmp/icy-fixture.mp3
```

On a test device, use `adb reverse tcp:8765 tcp:8765` and queue
`http://127.0.0.1:8765/radio.mp3` from a test build that permits cleartext HTTP.
For a local demo build, substitute that URL for the SomaFM sample and enable
the SDK's `cleartext-http` capability in `lighttool.toml`. Do not ship those
local edits.

- Attached: confirm raw title and URL updates reach `streamMetadata` without a
  media session.
- Detached: play **Groove Salad** and return to the SDK emulator's lock screen
  with **Audio Details** enabled. Check the title goes from **Groove Salad** →
  **Artist - First** → **Artist - Second** → **Groove Salad**, with **SomaFM**
  above it throughout. Release the handle while audio plays and confirm the
  third title still appears.
  A duplicate, a URL-only update, and an empty block should not change the
  lock-screen text. Reconnecting the handle or publishing titles should not add
  a playback request to the server log.
