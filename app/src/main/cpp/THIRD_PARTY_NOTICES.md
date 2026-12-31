# Third-party notices

## wimlib 1.14.5

MultiTool builds the libwim library from the official source archive:
https://wimlib.net/downloads/wimlib-1.14.5.tar.gz

Pinned SHA-256:
`84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194`

The Android build disables NTFS-3G and FUSE support and links only libwim. The upstream license permits this library build under LGPL-2.1-or-later; the full license is in `third_party/wimlib/COPYING.LGPL`.

Upstream: https://github.com/ebiggers/wimlib

MultiTool does not build or link wimlib-imagex, NTFS-3G, or FUSE integrations. Its Android API 26 compatibility patch treats reference-resource glob patterns as literal paths because bionic only added glob()/globfree() in API 28; this does not affect the split operation used by MultiTool.
