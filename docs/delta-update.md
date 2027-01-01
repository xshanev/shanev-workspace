# Delta updates

Typical releases change only `classes.dex` (~1.9 MB compressed);
the 22.9 MB Mihomo core is byte-identical between releases. A delta
patch (`scripts/make-delta.py`) carries only changed zip entries and
the app reconstructs the byte-identical new APK from the installed
APK, verifying SHA-256 of both ends. Signature stays valid; any
mismatch falls back to the full APK download automatically.

Measured 1.0.22 -> 1.0.23: patch 3.16 MB vs APK 27.28 MB. With
deterministic subset fonts (fetch-assets) fonts stop changing every
CI build, so a typical patch drops to ~2.2 MB.

## CI step still needed (workflow file)

After the release APK is built and before/while publishing the
GitHub Release, generate and upload the delta asset named
`shanev-space-v<new>-from-<previous>.delta`:

```yaml
- name: Make delta patch from previous release
  if: startsWith(github.ref, 'refs/tags/v')
  env:
    GH_TOKEN: ${{ github.token }}
  run: |
    PREV=$(gh release list --limit 5 --json tagName \
      --jq '[.[].tagName | select(. != "${{ github.ref_name }}")][0]')
    PREV_VER=${PREV#v}
    gh release download "$PREV" --pattern '*.apk' --dir /tmp/prev
    python3 scripts/make-delta.py /tmp/prev/*.apk \
      app/build/outputs/apk/release/app-arm64-v8a-release.apk \
      "shanev-space-${{ github.ref_name }}-from-${PREV_VER}.delta"
    gh release upload "${{ github.ref_name }}" \
      "shanev-space-${{ github.ref_name }}-from-${PREV_VER}.delta" \
      --clobber
```

Adjust the APK path to the signed release artifact the workflow
actually publishes. The app only uses a delta whose name matches the
installed version exactly; everyone else gets the full APK.

## Bigger lever: slim Mihomo build

`libmihomo.so` is 67.2 MB raw / 22.9 MB compressed in the APK
(80% of download). The upstream Android build includes gVisor TUN,
Tailscale and EasyTier mesh outbounds Shanev Space never uses (it
runs Mihomo as a mixed-port proxy via ProxyController, no TUN).
Building Mihomo from source in CI with tags
`no_tailscale,no_easytier` and without `with_gvisor` is reported to
drop ~12 MB raw per mesh stack and ~9 MB for gVisor, estimating a
core around 35-45 MB raw / 12-15 MB compressed, i.e. an APK around
16-19 MB. Trade-off: custom configs using Tailscale/EasyTier
outbounds or gVisor TUN would stop working; WireGuard outbound
remains. This needs a Go toolchain step in CI and device testing of
every proxy protocol before shipping, so it is not bundled into the
delta change.
