# Release notes template

Write every GitHub release in this shape so the in-app What's New
dialog can group it into colour-coded sections. Keep each bullet
one short sentence, user-facing (what changed for them, not
internal file names).

```
Date: 2027-01-01

## What's new
- Download indicator with size, speed and saved location.

## Improved
- Menu scrolling is smoother.

## Fixed
- Blob downloads from iframe file panels no longer stall.

## Performance
- Pages render faster on slow connections.

## UI
- Fullscreen button is now a slim edge tab.

## Security
- Session cookies are never written to logs.

## Breaking
- Android 7 and below are no longer supported.

## Removed
- Old guided tour card.
```

Categories and their dialog colours:

| Heading | Colour | Use for |
| --- | --- | --- |
| `## What's new` | green | brand-new features |
| `## Improved` | purple | existing things made better |
| `## Fixed` | cyan/blue | bug fixes |
| `## Performance` | teal | speed, size, battery |
| `## UI` | pink | visual/design changes |
| `## Security` | orange | security and privacy |
| `## Breaking` | dark red | anything that can break existing use |
| `## Removed` | red | features taken away |

Rules:
- `Date:` line optional but preferred (shown in the dialog).
- Use the headings above exactly; omit a section when empty.
  Aliases the parser also accepts: `New`, `Added`, `Changed`,
  `Bug fixes`, `Design`, `Privacy`, `Breaking changes`,
  `Deleted`, and the Indonesian equivalents.
- Per-line prefixes work too: `[Security] ...`, `Fix: ...`.
- One bullet per change, starting with `- `.
- Lines outside any section appear under "Also in this update"
  (grey), so nothing is silently dropped.
- No marketing filler, no internal jargon, no file paths.
