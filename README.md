# tv-playlist

Rebuilt every day from the public [iptv-org](https://github.com/iptv-org/iptv) US list.

| Playlist | Link |
| --- | --- |
| All channels with guide data | `https://raw.githubusercontent.com/joemamaa12/tv-playlist/main/us.m3u` |
| Comcast Seattle lineup, Xfinity numbers | `https://raw.githubusercontent.com/joemamaa12/tv-playlist/main/xfinity_seattle.m3u` |

Guide (add all three as EPG sources):

- `https://epgshare01.online/epgshare01/epg_ripper_US2.xml.gz`
- `https://epgshare01.online/epgshare01/epg_ripper_PLEX1.xml.gz`
- `https://epgshare01.online/epgshare01/epg_ripper_US_LOCALS1.xml.gz`

`mapping.json` links each iptv-org channel ID to its guide ID. Channels that are not in it are left out.
