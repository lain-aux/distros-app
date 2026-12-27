# Third-party code

## zygone

`third_party/zygone` is zygone, vendored at the commit this app is built against:

- Upstream: https://github.com/ravindu644/zygone
- Pinned commit: `72b97bc38142c4e69c3817e482a6b8a58e65bffa` (release v1.4.0)
- Tagged source: https://github.com/ravindu644/zygone/tree/72b97bc38142c4e69c3817e482a6b8a58e65bffa
- Licence: GNU General Public License, version 3 or later (GPL-3.0-or-later)

The tree is a byte-for-byte copy of that commit's files, with `.git` left out. Its
`LICENSE` file is the upstream one, unmodified: sha256
`3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`, which is the
hash of `LICENSE` at that commit. No upstream file has been edited, no field has
been added to its control structs, and nothing here is pushed back upstream.

The Distros app as a whole is distributed under the GPL-3.0 because it carries
this code.

## virglrenderer and libepoxy

`app/src/main/jniLibs/arm64-v8a/libvirglserver.so`, `libvirglrenderer.so` and
`libepoxy.so` are built here, not taken from a distribution, from:

- virglrenderer 1.3.0 (MIT), https://gitlab.freedesktop.org/virgl/virglrenderer,
  tag `virglrenderer-1.3.0`, configured with `-Dplatforms=egl -Dvenus=false
  -Dtests=false`;
- libepoxy 1.5.10 (MIT), https://github.com/anholt/libepoxy, tag `1.5.10`,
  configured with `-Degl=yes -Dglx=no -Dx11=false`;

both with the Android NDK 27 clang for arm64 (API 30). `libvirglserver.so` is
virglrenderer's `virgl_test_server`, linked with RUNPATH `$ORIGIN` so it finds
the two libraries beside it in the app's native library directory.

Nothing here is Termux's build of the same program. That build resolves EGL
through `/data/data/com.termux/files/usr/lib` and ANGLE under
`/data/data/com.termux/files/usr/opt/angle-android`, paths that only exist on a
phone with Termux installed, so it cannot initialise anywhere else. This build
has no such path: libepoxy asks for `libEGL.so.1` and `libGLESv2.so.2`, which the
app's own directory supplies as links to Android's `/system/lib64/libEGL.so` and
`/system/lib64/libGLESv2.so`, so the phone's own vendor-backed driver is what
virgl gets.

No upstream source is modified in the shipped libraries; the only local build
change is a shim for two platform headers the NDK does not ship (`log/log.h` and
`cutils/properties.h`), which adds no behaviour.
