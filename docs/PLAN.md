# Soundpack V2 implementation plan

[DESIGN.md](DESIGN.md) defines the protocol and user experience. This plan orders
the work and gives each step a testable outcome. The [archive](PLAN_V1.md) holds
the original survey, measurements and V1 implementation history.

## Usage tagging status

V2 supports [usage tags on individual entries](DESIGN.md#describe-a-collection).
The Manager supports [filtering and editing tags](DESIGN.md#filtering-and-editing-tags).

| Capability | Status |
| --- | --- |
| Start untagged | Implemented. Type IDs and file formats do not generate tags. The V1 adapter leaves usage empty. A blank type editor field assigns no tags. |
| Publish tags | Implemented. APK providers can set `usage` on a pack, a path pattern or a single entry. The most specific setting wins. |
| Tag linked folders | Implemented. In **Types → Edit → Usage tags**, enter space-separated tags. For an existing link, select the folder and choose **Apply current rules and storage**. Matching rules contribute their combined tags. |
| Query and display tags | Implemented. Kotlin and native clients can require all requested tags. The shared picker displays tags beneath each file. |
| Filter by tag in **Browse** | Implemented. Combine a type with any number of tags from readable providers. All selected tags must match. |
| Edit individual files in linked folders | Implemented. The owner can add or exclude tags for one file and restore folder defaults. |

**Regression coverage.** In one linked folder, `EntryTagsTest` tags `Kick.wav` as
`sample one-shot` and `Break.wav` as `sample loop`. Filtering by `sample` and
`loop` together returns only `Break.wav`. `FolderV2Test` checks that overrides
survive a rescan and that retagging preserves saved identities and file access.

## 1. Define the contract and test fixtures

- Add V2 discovery, routes, runtime type definitions, pack namespaces and named
  metadata queries to `soundpack-common`. Reuse the saved identity parser.
- Extend `soundpack-testkit` with a mixed collection, a custom type and a provider
  that can delay scans, disconnect and return conflicting metadata.
- Specify the optional management capability separately from file access. Define
  how an endpoint advertises its service and activity, the session messages, and
  how a user request for a foreground picker reaches the client helper.

**Acceptance.** An independent implementation can pass the read-only contract tests
without a hub or UI. Tests distinguish V1 and V2 discovery and reject invalid paths,
out-of-scope file requests, missing fast coverage, duplicate names and conflicting
metadata.

## 2. Upgrade readers before changing publishers

- Add universal discovery, paged queries, exact lookup and named metadata to
  the Kotlin and C APIs in `soundpack-common`. Update the picker to observe changes
  per provider and continue when another provider fails.
- Retain discovery of V1 per-kind providers, local folders and
  `org.androidaudioplugin.soundpack.types.V1`. Preserve formats and identity
  kinds without inventing usage tags. Prefer V2 for equivalent entries and retain V1-only content.
- Remove fixed Manager package targeting. Let the user choose among compatible
  hubs when handing off a folder.

**Acceptance.** Kotlin and C clients browse V1-only, V2-only and dual providers
without duplicates. They can open one available entry while a scan or slow
metadata query is blocked. Verify direct access with no hub and with two hubs
when one disconnects.

## 3. Publish packs and migrate folders

- Add universal providers to `soundpack-common`. Supply replaceable
  `filename` and `sf2.presets` implementations. Keep parsing out of listing queries.
- Publish V2 alongside existing V1 endpoints. Preserve original ids, kinds,
  paths, revisions and access limits. Retain ambiguous entries on their original
  endpoints until they can be resolved safely.
- Migrate folder registrations, grants, imports and edited types in place.
  Convert each folder-kind association into an assignment rule. Add incremental
  discovery, invalidation and recovery for removable storage.

**Acceptance.** Restore an existing project after changing the serving package.
Verify its pinned bytes and revision with a stale provider hint. Add a type at
runtime without expanding file access. Open an SF2 without running a slow provider,
then request presets by name. Disconnect USB storage during discovery and before
open. Verify completed imports survive and changed files refresh on reconnection.

## 4. Share one management screen

Build the [folder workflow](DESIGN.md#folder-workflow) on the existing
`SoundpackFoldersScreen` and `SoundpackFoldersActivity`. Move reusable type
editing and folder controls into `soundpack-ui-compose`. Keep registry operations
in `soundpack-common`. Use the shared screen in the Manager and the embedded
sample. Support a compact, single-pane layout and an expanded list with details.

**Acceptance.** Exercise add, type selection, both storage modes, retry, rescan
and unlink in both apps. Check that the UI identifies the owner and sharing scope.
Canceling selection leaves the old configuration intact. No client duplicates the
folder form or type editor.

### Reuse the selector in plugin views

`soundpack-ui-compose` includes [`SoundpackSelector`](DESIGN.md#plugin-selectors).
Sfizz uses it for browsing and inline folder management. The plugin supplies
the resource query, loader and parameter controls.

**Regression check.** Open Sfizz's native UI in AAP Host Sample. Load the
bundled piano, cancel a folder picker, then link a test folder in place.
Verify that Android names Sfizz as the grant recipient, the new SFZ loads in
the same plugin instance, and unlinking removes the registration. Repeat the
selector check in the standalone app.

## 5. Embed management across processes

- Implement the [panel service and client helper](DESIGN.md#embedded-panel).
  Keep Compose on the rendering side. Provide a sample client that only hosts
  the surface and delegates foreground requests.
- Connect, resize, disconnect and recreate sessions. Test touch, focus, keyboard
  input, accessibility, concurrent clients and unexpected process death.
- Exercise the owner activity for folder grants and full-screen fallback. Verify
  the activity result updates the same registry as the embedded screen.

**Acceptance.** On a physical Android device, add a folder from inside a client,
return to the panel and observe the new pack without reopening the client.
Verify only the selected owner receives the tree grant. Repeat with a canceled
picker, rotation and a disconnected service. Confirm clients can still read packs
when the management capability is absent.

## 6. Extend acquisition independently

Prototype a Manager access handler with a website or app export fixture. Keep
authentication, downloads and caching in the source app. Choose specific services
and handler packaging separately from the V2 release.

**Acceptance.** An unchanged V2 client reads authorized results. Exercise interrupted
downloads, offline access and revoked authorization. Check that private credentials
and temporary URLs never appear in catalog rows or saved identities.
