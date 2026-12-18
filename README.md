# tv-playlist

Rebuilt every day from the public [iptv-org](https://github.com/iptv-org/iptv) US list.

| Playlist | Link |
| --- | --- |
| All channels with guide data | `https://raw.githubusercontent.com/joemamaa12/tv-playlist/main/us.m3u` |
| Comcast Seattle lineup, Xfinity numbers | `https://raw.githubusercontent.com/joemamaa12/tv-playlist/main/xfinity_seattle.m3u` |

Guide (one small file covering just these channels, rebuilt daily from epgshare01):

- `https://raw.githubusercontent.com/joemamaa12/tv-playlist/guide/guide.xml.gz`

`MonkeTV.apk` is the Monke TV player for Fire TV / Android TV with the playlist and guide built in.

`mapping.json` links each iptv-org channel ID to its guide ID. Channels that are not in it are left out.

## Monke TV for Windows

Download and run: `https://github.com/joemamaa12/tv-playlist/releases/download/pc/MonkeTV.exe`

The source is in `pc/`; the .exe is rebuilt automatically whenever that folder changes.
