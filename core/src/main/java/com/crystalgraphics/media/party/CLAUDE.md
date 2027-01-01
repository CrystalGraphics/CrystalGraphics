# media/party

Watching together. **Using it: `docs/MEDIA.md` § *In the world*.**

- The server keeps `position` at server millisecond `at`, never a running time: nothing is sent while it plays.
- A client's clock is the quickest recent round trip (`TIME`), as NTP picks its sample.
- Correction is `CgWatchSync`: rate within half a second, a seek past it. A player that is not `steady` is left alone.
- Addresses are a server's: `CgMedia.openFromServer` only.
