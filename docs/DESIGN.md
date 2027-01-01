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
| `Keys/Piano.sf2` | `instrument`, `piano` | SoundFont tagged by its publisher |
| `Strings/Main.sfz` | — | Untagged instrument definition |
| `Strings/C4.wav` | — | Dependency of the SFZ instrument |

**Format** describes how to decode an entry. **Usage tags** describe what it is for.
A WAV extension or duration alone cannot tell a DAW whether a recording is a loop,
an effect audition track or a supporting sample.

**Entries start untagged.** The table illustrates tags that a user or publisher
can supply. Neither the SDK nor the V1 adapter derives tags from the type ID,
file extension, path or media contents. For example, query `type=sf2` to browse
SoundFonts and add `usage=drums` to require a tag supplied by the owner.
An untagged entry remains selectable in the unfiltered listing.

A **resource type** is a saved selection by filename patterns, MIME types and usage
tags. The Manager and embedding apps offer editable defaults for `sfz`, `aria`,
`sfz.aria`, `sf2`, `jsfx` and `hostsample`. Users can add their own types, rename them without changing their
provider-local ids, remove them or reset defaults. Preserve unfamiliar tags.

**ARIA** (`aria`) lists `*.xml`: the ARIA engine's banks, and its GUIs as well. The
SFZ programs of the banks are readable files but not entries, so a player can only
load them when the folder also has the SFZ type.

**SFZ+ARIA** (`sfz.aria`) lists `*.sfz` and the ARIA engine's `*.bank.xml`. Its SFZ
files are published as `sfz` too, so SFZ players find them, and saved projects keep
working when a folder changes from one type to the other. The V1 endpoints don't
serve either ARIA type.

Publishers can set pack and directory defaults and override them per entry. Linking
a folder with a type copies its format criteria and assigns its tags to matching
entries. Multiple assignments combine. Editing a saved selection changes future
queries. Applying edits to existing folder rules is a separate user action.

On upgrade the owner clears the old single-ID default on built-in folder rules
with no saved tag setting. Earlier versions stored automatically filled IDs and
intentional tags identically for custom and explicitly edited types. Those
settings are preserved. To remove one, open the type in **Types**, clear **Tags**,
save, then choose **Use the new settings** on the affected folder.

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

<img src="images/manager-app-export.png" width="280" alt="Manager Exports tab with SF2 selected, a published filename of Sines.sf2, and Copy and share or Cancel actions">

The Manager's **Files** tab is a prototype for standalone documents. The user
taps **Add file**, chooses it in Android's document picker, reviews the filename and
type, and selects **Copy and share**. Only the completed local copy is listed.

## Reusable resource management UI

The Manager, embedded sample and remote panel use the same folder controls from
`soundpack-ui-compose`. The native sample hosts the panel in a plain Android view.
Browsing and opening sounds stay independent of management.

The screenshots below show the running apps on a Pixel 11 Pro Fold. Most predate the
current layout, described under [Folder workflow](#folder-workflow).
The earlier [folder concept](images/manager-folders.png) and
[DAW concept](images/manager-embedded.png) illustrate the original design.

### Browsing by folder

The Manager's **Browse** tab and the embedded sample use the same Compose
`SoundpackPicker`. Each pack starts expanded. Within it, tap a folder to
expand or collapse it. Folders appear before files, with each group sorted by
name. Tapping a file selects the original entry and preserves its identity.

The picker splits `group_path` on `/`. Linked folders use the file's parent
directory. An APK can supply a different browsing hierarchy. An empty group
places the entry directly under its pack. Only matching entries and their
ancestors appear.

The picker shows the first page of each pack and loads the rest automatically
in the background. Counts include all matching entries loaded so far, including
those in nested folders. Open folders stay open as pages arrive or a provider
refreshes its listing. If loading fails, **Retry** resumes from the visible entries.

| Manager browsing a linked SFZ folder | Embedded sample selecting a SoundFont |
| --- | --- |
| <img src="images/manager-folder-tree.png" width="285" alt="Manager with SFZ selected, All tags active and 578 linked entries under Programs"> | <img src="images/embedded-folder-tree.png" width="285" alt="Untagged linked SoundFonts above Sample Sines, with Clicks selected and the Click Kit preset displayed"> |
| **SFZ** filters by type. Leaving **All tags** selected keeps the untagged guitar patches visible. | The Sample Sines publisher tagged Clicks with `instrument`, `drums` and `percussion`. The linked SoundFonts above it have no tags. |

### Filtering and editing tags

In **Browse**, choose a resource type or leave **All types** selected. The
second row lists usage tags from the matching entries across providers. Select
one or more tags to require all of them. **All tags** clears the tag filter
and keeps the type selection. Changing tags filters the pages already loaded
and any that arrive later, without restarting provider discovery.

Select an indexed file in a folder linked by this app and choose **Edit tags**.
Enter space-separated tags and choose **Save**. A blank field removes all
current tags. To undo file-specific changes, choose **Use folder tags** and
save. If a file no longer matches a filter, clear the filter to find it again.
The embedded sample offers the same editor for its own folders. Another
provider's entries remain read-only.

In this example, the user created a **Drum test** type for `*.wav` and explicitly
assigned `sample` to the folder. Both files inherit `sample`. The user adds
`one-shot` to `Kick.wav` and `loop` to `Break.wav`.

| Add `loop` to Break.wav | Require both `sample` and `loop` |
| --- | --- |
| <img src="images/manager-edit-tags.png" width="285" alt="The file editor shows sample inherited from the folder and sample loop entered for Break.wav"> | <img src="images/manager-tag-filter.png" width="285" alt="Both loop and sample are selected. Only Break appears, excluding the one-shot Kick."> |

The owner stores additions and exclusions by folder ID and relative path.
New folder rules contribute their tags unless explicitly excluded. The edits
survive rescans and temporary storage loss. A replacement at the same path
inherits them. Unlinking the folder removes them. Changes notify V2 readers
without modifying the files, saved identities or access permissions.

### Give a file its URI

A linked folder's pack ID is a hash of its location. That works for a folder that is
in the same place everywhere, but not for a sound pack users download and extract
themselves: on each device a saved project would need another URI. The user can
therefore give any file in a linked folder, or in **Files**, a URI that names its content.

```text
commons-soundpack://sfz/org.example.orchestra/Strings/violin.sfz
    → folder saf-3f…, VPO-3.2 (1)/Strings/violin.sfz
```

Select a file in **Browse** and choose **Set URI**, or use **Add URI** in the **URIs**
tab. The URI has the [usual identity format](#preserve-project-identities), so clients
need no changes. An option sets matching URIs for the other files around the chosen one.

- The Manager publishes the URIs as live packs of their own in V2. The V1 endpoints
  don't have them. Each file is listed once, under its URI. Its old identity still opens.
- **An instrument finds its samples through the directories its URI and its path have in
  common.** In the example the pack's root is `VPO-3.2 (1)`, so `../Samples/a.wav` still
  works. Files outside of that root are not part of the pack. Self-contained types such as
  SF2 share only the mapped files. When two instruments of a pack place different files at
  one path, neither is served. Use separate pack IDs or directories for them.
- The URI keeps the file's extension and cannot use the pack ID of a folder or file the
  Manager already has. The URI's kind is listed first in `identity_kinds`. Tags stay with the file.
- Mappings survive a rescan, a missing file and **Remove folder**. The **URIs** tab shows
  which ones don't work, and can point them to another file.

**Export** writes every mapping to a JSON file, and **Import** reads one. An import
validates the whole file before it changes anything.

```json
{
  "format": "soundpack-uri-mappings",
  "version": 1,
  "mappings": [{
    "uri": "commons-soundpack://sfz/org.example.orchestra/Strings/violin.sfz",
    "pack": "saf-3f…", "path": "VPO-3.2 (1)/Strings/violin.sfz", "size": 18230
  }]
}
```

`pack`, `path` and the optional `size` say where the file was on the exporting device.
If it is there on this one too, it is used. Otherwise the import, and later **Find missing
files**, look where the working URIs of the same pack imply, then for one file with the same
name and size. Without a single best match the user chooses the file. An import replaces a
working URI only if the file it names is on this device. The exported file reveals the names
and paths of the mapped files, and nothing else about the folder.

### Plugin selectors

`SoundpackSelector` wraps the same picker in an expandable control. A plugin
provides an `EntryQuery`, a loader for the selected identity and optional
controls. The selector keeps selection and loading state per view. The plugin
owns the running instrument and saves its identity across sessions.

When folder management is enabled, **Folders** swaps the controls for the
owner's folder panel in the existing view. For example, when AAP Host Sample
displays Sfizz's native UI, Sfizz owns the panel and receives the folder grant.
The DAW needs no Soundpack dependency or access to Sfizz's private folders.

Only operations such as acquiring a grant or sharing a folder need a foreground
launch. A service-hosted plugin can launch the picker when its visible host
allows activity starts on the service binding. Otherwise, use
`launchFolderIntent` to route requests through the owning app's foreground UI,
or let users link folders in the standalone app. The picker activity is private
to the owner. An unrelated host cannot start it directly.

### Folder workflow

1. **The list of folders is the first page.** It says who can read them and shows each
   folder's name, location, number of sounds found, storage mode and any problem. An
   app with private folders also lists, read-only, those shared by other apps.
2. **Add folder** asks what the folder contains, then opens the system picker. A plugin
   whose query implies the type goes straight to the picker. The user returns to the
   list, where the new folder is highlighted while it is scanned. New folders are used
   in place. In a shared collection each type states which files apps can read.
3. Tapping a folder opens its settings: what it contains, **Keep an offline copy**,
   **Scan again**, sharing and **Remove folder**. Unsaved choices show **Save changes**.
   Removal explains which local copy is deleted. Never delete the original folder.
4. Indexing and copy progress appears in the list without blocking browsing.
5. **File types** opens the shared type editor. The Manager has it in its **Types** tab.

Every page scrolls, as a plugin view can be small. The panel must not open dialogs or
popups, because a hosted view has no window for them.

**`soundpack-ui-compose` uses only stable Compose APIs.** The app decides which Compose
version runs, and experimental functions change their signatures between versions.
For example, `FlowRow` compiled against foundation 1.8 throws `NoSuchMethodError`
with 1.10.

| Shared collection in the Manager | Private collection in the embedded sample |
| --- | --- |
| <img src="images/manager-add-folder.png" width="285" alt="Manager asking what a new folder contains, with the files each type makes readable"> | <img src="images/embedded-private-folder.png" width="285" alt="Embedded sample's private folder form with SF2 selected and access restricted to matching files"> |
| SFZ instruments can refer to samples and includes elsewhere in the tree. | A SoundFont is self-contained. The app can limit access to matching files. |

### Embedded panel

The two buttons at the top of the native sample illustrate two integrations.
**Soundpack Manager** embeds the selected provider's panel. **Open Soundpack
Manager** launches its full-screen activity. The labels come from the installed
provider.

| Linking SoundFonts in the native client | Editing the SF2 type in the same panel |
| --- | --- |
| <img src="images/native-panel-folder.png" width="285" alt="The native sample hosts the Manager's New folder form with SF2 and Use in place selected"> | <img src="images/native-panel-editor.png" width="285" alt="The SF2 type editor shows the sf2 and sf3 file patterns and an empty Usage tags field"> |
| The Manager offers the same folder controls inside the native client. | The file patterns select SoundFonts. Leaving **Usage tags** blank assigns no tags. |

#### From folder selection to a playable resource

In this example a user taps **Add folder** in the native sample, chooses **SF2** and
picks the folder. After returning to the list the user opens the folder, turns on
**Keep an offline copy** and saves the change.

| 1. Android grants the Manager access | 2. The native sample hosts the settings | 3. A different client opens the sound |
| --- | --- | --- |
| <img src="images/panel-folder-permission.png" width="245" alt="Android asks whether Soundpack Manager may access SoundpackV2Piano containing Sines.sf2"> | <img src="images/native-panel-import.png" width="245" alt="SoundpackV2Piano in the embedded Manager with Import a copy selected, plus Rescan and Unlink controls"> | <img src="images/embedded-client-soundfont.png" width="245" alt="Embedded sample with Sines from SoundpackV2Piano selected, a saved identity and the Sine Lead and Sine Pad presets"> |
| The grant belongs to the provider. | The Manager keeps a local copy of the SoundFont. | The embedded client selects the untagged copy under **SoundpackV2Piano** and requests `sf2.presets`. |

#### Recovering folder access

For this walkthrough we temporarily moved the original folder after the import.
The Manager reported the source unavailable, and the embedded client could
still open the local copy and display **Sine Lead** and **Sine Pad**.

<img src="images/native-panel-recovery.png" width="275" alt="Embedded folder settings reporting the source unavailable, offering Restore access and explaining offline copies">

**Retry** rescans the source with the existing grant. If Android revoked access,
**Restore access** opens the owner's picker at the original folder. A different
folder or a canceled picker leaves the registration unchanged. Restoring the
grant keeps the same pack ID, assigned rules and storage mode. A completed
import remains readable while the source is unavailable.

#### Ownership and session lifecycle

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

### Panel wire format

The optional `info` keys `managementService` and `managementActivity` contain
flattened Android component names. Resolve both against the selected authority's
package. The client binds explicitly and exchanges Android `Message` objects via
`Messenger`. The reply binder identifies the client. Each message carries a
`session` long in its data bundle. Ignore replies for earlier sessions.

| Message | Direction | Bundle fields in addition to `session` |
| --- | --- | --- |
| 1 · Connect | Client to owner | `display`, `width`, `height` as integers in display pixels, `hostToken` binder and optional `inputTransferToken` on API 35+ |
| 2 · Attached | Owner to client | `surfacePackage` for the client's SurfaceView |
| 3 · Resize | Client to owner | `width` and `height` in pixels |
| 4 · Close | Client to owner | None |
| 5 · Foreground | Owner to client | `request`, a one-shot immutable activity PendingIntent created by the owner |
| 6 · Focus | Owner to client | None. The client requests focus for its SurfaceView. |

Set `replyTo` on every client message. Only launch a foreground request when
the selected panel is visible in an active foreground activity, the activity
window or embedded surface holds focus, and the creator matches the provider.
Folder picker results stay with the owner. Clients observe
catalog changes through the normal content URIs.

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
  app may need a fresh folder grant. Users can [give its files URIs](#give-a-file-its-uri)
  that don't depend on the location.
