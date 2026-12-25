# Third-party notices

Droidian Desktop is distributed under GPL-3.0-or-later. Some components are derived from or built using these upstream projects:

- **PRoot**: Termux PRoot v5.1.107.96, GPL-2.0-or-later. Source archive is fetched by `scripts/proot/build.sh` and verified against the pinned SHA-256 in that script. Upstream: https://github.com/termux/proot
- **talloc**: version 2.5.0, LGPL-3.0-or-later. Source archive is fetched by `scripts/proot/build.sh` and verified against the pinned SHA-256 in that script. Upstream: https://www.samba.org/ftp/talloc/
- **PTY helper**: adapted from Tessera Linux, GPL-3.0-or-later. Upstream: https://github.com/daryan044/tessera-linux

The corresponding upstream source is fetched or included under `scripts/proot/` and `app/src/main/cpp/`. Consult the upstream repositories for their complete license texts and notices.
