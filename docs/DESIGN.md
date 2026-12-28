# Soundpack V2 for Android

A DAW can browse and open sound resources from installed apps, user-selected folders
and independent hubs through one read-only protocol. Publishers can add formats and
users can define resource types without changing an Android manifest.

See the [implementation plan](PLAN.md) for migration and acceptance tests. Older
numbered references in the source refer to the [archived plan](PLAN_V1.md).

## Who implements what

| Component | Responsibility |
| --- | --- |
| Contract and test kit | Define discovery, queries, file access and saved identities. Check independent implementations against the same rules. |
| Provider SDK | Publish one or more packs from an app. Supply replaceable metadata providers. |
| Client libraries | Discover sources, query entries and open files from Kotlin or C. Offer an optional Compose picker. |
| Host core and UI | Manage linked folders, imports and indexing. Apps can embed the core with their own UI. |
| Soundpack Manager | Let users organize and share collections across apps. Support additional sources through access handlers. |

**No hub is required.** A client contacts each provider directly. Several hubs can
coexist, including hubs backed by proprietary services. A hub can also browse other
providers. Discovery alone never republishes their content. Any app can implement
the protocol independently of these libraries and AAP.

## Discover providers

Declare one `ContentProvider` per sharing boundary. Each can serve mixed collections
and any number of runtime resource types.

| Boundary | Authority | Discovery |
| --- | --- | --- |
| Public | `${applicationId}.soundpack` | Exported with action `org.androidaudioplugin.soundpack.V2` |
| App-private | `${applicationId}.soundpack.local` | Unexported, resolved directly by the owning app |

The client AAR declares the public action in `<queries>`. Use
`queryIntentContentProviders` to find all matching authorities. Check that
`call("info")` returns `protocolVersion = 2` and read any advertised `capabilities`.
Refresh discovery on package changes. Publish results and errors per endpoint so
one slow or unavailable hub cannot block the browser.

## Describe a collection

A **pack** contains **entries** that users can select and **files** that engines
can read. An entry has one normalized path within the pack and can have multiple
uses. An instrument's supporting files appear in the browser only when explicitly
published as entries.

| Path | Usage tags | Role |
| --- | --- | --- |
| `Songs/Mix.wav` | `hostsample` | Song or excerpt for auditioning an effect in aaphostsample |
| `Drums/Kick.wav` | `sample`, `one-shot` | Drum pad |
| `Drums/Break.wav` | `sample`, `loop` | Loop for a DAW |
| `Keys/Piano.sf2` | `sf2` | SoundFont |
| `Strings/Main.sfz` | `sfz` | Instrument definition |
| `Strings/C4.wav` | — | Dependency of the SFZ instrument |

**Format** describes how to decode an entry. **Usage tags** describe what it is for.
A WAV extension or duration alone cannot tell a DAW whether a recording is a loop,
an effect audition track or a supporting sample.

A **resource type** is a saved selection by filename patterns, MIME types and usage
tags. The Manager and embedding apps offer editable defaults for `sfz`, `sf2`, `jsfx`
and `hostsample`. Users can add their own types, rename them without changing their
provider-local ids, remove them or reset defaults. Preserve unfamiliar tags.

Publishers can set pack and directory defaults and override them per entry. Linking
a folder with a type copies its format criteria and assigns its tags to matching
entries. Multiple assignments combine. Editing a saved selection changes future
queries. Applying edits to existing folder rules is a separate user action.

## Query and open

Routes are relative to `content://<authority>`. Encode list-valued columns as JSON
arrays of strings. Clients should accept unfamiliar `source` values.

| Route | Result |
| --- | --- |
| `/types` | `type_id`, `label`, `description`, `file_patterns`, `mime_types`, `usage_tags` |
| `/packs` | `namespace`, `pack_id`, `label`, `revision`, `source`, `live`, `catalog_state`, `file_count`, `total_bytes`, `summary`, `license` |
| `/packs/<id>/entries` | `entry_path`, `identity_kinds`, `label`, `group_path`, `scopes`, `extension`, nullable `mime_type`, `usage_tags`, fast `metadata` |
| `/packs/<id>/metadata-providers` | Supported metadata types with `name` and `speed` |
| `/packs/<id>/metadata?path=<path>&name=<name>` | `details_state` and the requested `metadata` |
| `/packs/<id>/files` | In-scope files including dependencies, with `path`, `size` and `last_modified` |
| `/packs/<id>/rev/<rev>/files/<path…>` | Read-only `openAssetFile` |

A client can browse loops, select a provider-defined type or look up one entry.

```text
/packs/org.example.studio/entries?usage=sample&usage=loop&limit=100&offset=0
/packs/org.example.studio/entries?type=sf2
/packs/org.example.studio/entries?path=Drums%2FKick.wav
```

Match any specified format (`extension` or `mime`) and all requested `usage` tags.
For type definitions, match filename wildcards case-insensitively, including `*.`
for extensionless files, or match a declared MIME type. Omitted criteria impose no
restriction. Intersect explicit filters with `type`. Unknown types yield no matches.
Filter before paging in stable path order. An exact `path` lookup returns at most one
entry. Opening it must not enumerate the rest of the pack.

Return a regular, seekable file descriptor with a finite length and a 64-bit start
offset. Honor APK asset ranges. For streams, cache only the requested file before
returning a descriptor. Keep IPC off the UI and audio threads. Support lazy file
enumeration, prefetch, read-only mapping and incremental materialization for engines
that require filesystem paths.

## Provide metadata by name

Each Soundpack provider supplies at least one fast metadata provider and may add
others. Every metadata provider has a stable, nonempty **name** identifying its
type and payload schema. Names are unique within a pack. Apps can supply their own
namespaced types. Clients can enumerate names and speeds without running extractors
or request a known name directly.

| Speed | Contract | Suggested SDK default |
| --- | --- | --- |
| `fast` | Required for every entry. Use bounded work on already available data. | `filename` returns `Piano.sf2` from the path. |
| `slow` | Optional. All content parsing belongs here, including reading headers. | `sf2.presets` reads bank, program and name records from `pdta/phdr`, skipping sample data. |

**Listings use fast metadata only.** Never open media, walk a directory, contact a
service or wait for a parser to answer a listing query. Cached or precomputed parser
results still belong to the slow interface. Providers can replace the SDK defaults.

A filename is sufficient to browse SoundFonts. usf2plugin can open the file and use
its own parser. A client that wants program names can request them separately.

```text
/packs/org.example.studio/metadata?path=Keys%2FPiano.sf2&name=sf2.presets
```

Return `ready` with the payload, `pending` while background work runs, or
`unavailable` for an unsupported name or failed extraction. Coalesce requests by
entry, source version and name. Notify observers of the metadata URI on completion.
A missing result leaves the file selectable.

Multiple metadata providers can contribute complementary fields or agree on a value.
**Contradictory values for the same field, entry and source version invalidate the
Soundpack provider.** Report the contributors and field when detected. Ignore absent
fields and discard obsolete results before comparing. Never invoke slow providers
just to check consistency during browsing.

## Manage sources and access

### Folders and removable storage

Register a folder selected through the Storage Access Framework (SAF) immediately.
Let the user link it in place or import a local copy. Discover entries incrementally
in the background, prioritizing requested paths. APKs can ship a listing. A complete
index is optional, even on first use.

| `catalog_state` | Client behavior |
| --- | --- |
| `loading` | Show partial results and observe further batches. |
| `ready` | Browse the last complete listing. Opening a file can still fail. |
| `stale` | Treat earlier observations as tentative while refreshing. |
| `unavailable` | Keep the registration and saved references for recovery. |

Observe `/types` for definition changes and `/packs` for catalog changes. Restart
paging when entries change. Refresh live caches after process restart, source
changes, folder edits or retry. Discard late scan results after unlink or disconnect.

If a USB drive disappears between listing and opening, report a recoverable failure
even without a removal notification. Invalidate the failed entry and check the
source asynchronously before marking the whole pack unavailable. Keep completed
imports accessible. An interrupted scan must never prune them. Refresh the affected
source and its metadata on reconnection.

### Sharing boundaries

Enforce the approved scope on every listing and direct open. Standalone audio and
SoundFonts normally expose only approved entries. SFZ and JSFX may require an
explicitly shared tree for samples, includes and imports. Normalize relative paths
inside the root. Reject absolute paths, escapes and hidden files.

Changing tags or filters never expands access. Confirm any wider sharing with the
user. For folder handoff, discover compatible receivers, let the user choose a hub
and grant the tree only to that component. The receiving hub confirms what to share.

### Website and app access handlers

A Manager access handler can resolve a catalog URL or an app export, handle sign-in
and retrieve selected resources in the background. Show progress, cancellation and
offline availability in the hub. Publish only authorized content through the same
provider API. Keep credentials and temporary download URLs private. Other hubs can
use their own acquisition mechanisms. Service integrations and handler packaging
can evolve independently of the protocol.

## Reusable resource management UI

The proposed **Manage soundpacks** panel lets a DAW host the management UI
without implementing its own controls or depending on Compose. Build one adaptive
screen in `soundpack-host-ui` for the standalone Manager, apps that embed host core
and remote panels. Keep the resource picker separate so selecting a sound never
requires opening management controls. The illustrations below are design concepts.

### Folder workflow

1. Show the owner of the collection and who can read it. List folders with their
   resource types, storage modes and availability. Offer retry or relink for a
   disconnected source.
2. **Add folder** lets the user choose a folder and resource type. **Manage types**
   opens the shared type editor. Show which files the selected rule exposes,
   including a whole-tree warning for instruments with dependencies.
3. Offer **Use in place** for direct access or **Import a copy** for offline use.
   Explain storage cost and availability. Confirm the scope before sharing.
4. Show indexing and copy progress without blocking browsing. Allow changing
   assignments or storage mode, rescanning and unlinking. Explain which local
   copies will be removed. Never delete the original folder.

![Concept for adding a folder, choosing its resource type and deciding whether to import a copy](images/manager-folders.png)

*Concept mockup. The standalone hub manages folders shared with soundpack clients.*

### Embedded panel

![Concept for a DAW with its arrangement on the left and a soundpack management panel on the right](images/manager-embedded.png)

*Concept mockup. The DAW supplies space for the panel. The selected hub renders its
own management controls.*

The registry belongs to the app providing the UI. An in-process screen or a
private service manages the client's own folders. A remote hub manages only its
own collections. Embedding a panel grants neither app access to the other's
private folders. Host core remains usable without any UI.

On Android 11 and later, offer the panel through
[`SurfaceControlViewHost`](https://developer.android.com/reference/android/view/SurfaceControlViewHost).
Use `AudioPluginViewService` and `AudioPluginSurfaceControlClient` in `aap-core`
as references for session handling. The `MidiKeyboardViewService` and
`MidiKeyboardSurfaceControlClient` pair in `resident-midi-keyboard` illustrates
the basic exchange. Neither project is a dependency.

1. A provider can advertise an optional management service and foreground activity
   in its V2 capabilities. The client verifies that the components belong to the
   selected provider's app and binds explicitly to its service. Ordinary catalog
   access never requires a UI service.
2. A client helper owns the `SurfaceView`. Once attached and measured, it sends
   the display id, dimensions and host token or supported input transfer token.
   The service creates one view host per session and returns its `SurfacePackage`.
   Attach it with `SurfaceView.setChildSurfacePackage()`.
3. Forward size changes, handle focus and keyboard input, and discard stale replies.
   Close each session on detach or peer death. Release its view host, dispose of
   unused packages and unbind. Recreate the session after reconnecting.
4. Apply edits through the owner's registry. Existing catalog observers refresh
   every client. Use the UI connection only for session control and foreground requests.

**Folder grants need a foreground flow.** The client helper can launch the owning
app's picker activity from a visible activity on user request. The owner receives
and persists the grant. Handle cancellation without modifying the registry.
When embedding is unavailable, offer the full management activity. If the client
itself cannot start activities, direct users to the owner's app. Avoid depending
on background launches from the embedded service
([Android restrictions](https://developer.android.com/guide/components/activities/background-starts),
[local test S5](spikes.md#s5-activity-starts-from-a-service-hosted-plugin-ui)).

## Preserve project identities

Publishers declare a stable reverse-DNS **namespace** in pack metadata. The fully
qualified pack id combines that namespace and a local id. A hub preserves both
when importing a pack. Neither depends on an Android package name.

```xml
<pack namespace="org.example" id="org.example.studio"
    label="Studio" revision="3" assetRoot="studio" />
```

Save each entry using the existing identity format with percent-encoded paths.
Resolve the Android content URI when opening the project.

```text
commons-soundpack://<kind>/<packId>/<entryPath>?rev=<revision>&via=<authority>
```

- Assign a stable kind on first publication. Save the first id in `identity_kinds`
  and accept every listed id on restore. Retagging never changes saved references.
- Treat `via` as an optional hint. If the publisher changes its application id,
  rediscover the pack and entry. Match pinned immutable revisions exactly. Live
  folders default to the latest content. Retain unresolved references for retry.
- Group equivalent entries by pack id and path while keeping alternative sources
  and revisions. A namespace alone cannot prove origin. Surface conflicting copies
  of the same immutable revision for the user to resolve.
- A folder without publisher metadata keeps its deterministic `saf-…` id derived
  from the SAF authority and tree document id, with a null namespace. A different
  app may need a fresh folder grant.
