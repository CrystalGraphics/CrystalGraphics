# media/party

Watching together. **Using it: `docs/MEDIA.md` § *In the world*.**

- The server keeps `position` at server millisecond `at`, never a running time: nothing is sent while it plays.
- A client's clock is the quickest recent round trip (`TIME`), as NTP picks its sample.
- Correction is `CgWatchSync`: rate within a second, a seek past it. A player that is not `steady` is left alone, and
  rejoins by a seek. A seek aims ahead by how long the last one took.
- The server carries state, never a video's bytes, except a hosted file with no mirror (`CgMediaHosting`).
- **A reference came from somebody else.** A client opens a web one only after `CgMediaTrust`, from public addresses only;
  never a file path of the player's. yt-dlp runs only after the player agreed to YouTube.
- Commands and reports carry the timeline's `revision`; a stale one is dropped.
- The viewers a server knows are those whose `TIME` calls it heard lately: ranged objects expose no viewer list.
