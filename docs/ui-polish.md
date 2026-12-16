# XLink interface polish

The user selected **Calm graphite / Спокойный графит** after reviewing the three
interactive directions. Implementation is authorized in this style.

## Design and implementation plan

Use a soft graphite background, flat contact rows with subtle dividers, quiet
initial avatars, petrol blue chat bubbles, cyan accents, rounded controls and
monospace account IDs. Preserve the
screen flow, view IDs, click actions and message/call state ownership.

1. Replace scattered presentation colors with shared Android color resources.
   Increase text contrast, including timestamps on outgoing photo messages.
2. Align XML and programmatic views: consistent contact rows, quiet avatars,
   spacing, rounded shapes, focus/ripple/disabled states and dark dialogs.
3. Give search its own row and allow the composer to grow with its text. Keep
   compact screens usable, with 48dp action targets and consistent vector icons.
4. Verify resource compilation, Kotlin, existing JVM regressions and lint. Check
   that existing binding IDs/types and actions survive. Review the combined
   changes independently before accepting them.

This is a presentation change, not a messaging or storage refactor. Existing
behavior tests remain the regression baseline; no implementation-mirroring tests
are added for colors or spacing. No dependencies or APK are introduced.

The starting worktree already contains unreleased changes. Before editing, the
current UI resources, manifest and MainActivity were copied to the session's
`outputs/xlink-design-2026-12-16/before` directory for a task-specific comparison.
No Android device is connected; native visual verification must be reported
separately from compile/static checks.

## Implemented

- `MainActivity.kt`: flat contact rows with initials and dividers; readable empty
  and filtered states; shared colors for messages, reply blocks, timestamps and
  photo transfer states. Existing sorting, unread/delivery calculations, click
  actions, media handling and QR pixels are retained.
- `res/layout/activity_main.xml`: separate search row, larger list heading,
  flexible composer, 48dp actions, scrollable forms and an opaque lock overlay.
  All 77 existing binding IDs and their concrete types are preserved.
- `res/values`, `res/color`, `res/drawable`: shared graphite palette, dark theme,
  stateful buttons/fields, vector icons, flat rows and message surfaces. Removed
  the unused badge background and obsolete control color.
- `AndroidManifest.xml`: selects the shared dark theme for the existing screens
  and dialogs. QR labels and full-screen photo buttons use the matching text
  colors. No new dependency or messaging/storage layer is added.

## Verification

The final `:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug` run
succeeded. There are **238 passing JVM tests in 39 suites**, with no failures or
errors. Lint completed without new findings; the existing baseline was not
expanded. `git diff --check` passed.

The independent UI contract check parsed 56 resource XML files, verified all
77 original IDs/types, the topmost opaque clickable lock overlay and unchanged
binding references. Metadata contrast is 6.84:1 on incoming bubbles and 5.37:1
on outgoing bubbles; primary button text contrast is 8.90:1.

The separate interactive menu mockups were checked at normal and compact widths
with no horizontal overflow or script errors. They are design previews, not
native screenshots. No connected device or native renderer was available, so
on-device appearance, keyboard behavior and large-font layouts remain a visual
verification gap. No APK was created. The structural Graphify index was updated;
its older snapshot sidecars were not republished as a newly verified snapshot.
