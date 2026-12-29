# soundpack-provider-for-android

Android libraries and an optional Soundpack Manager for publishing and reading
sound resources across apps. A DAW can read a V2 provider directly, use its own
private folders, or work with multiple independent hubs. Existing per-kind
providers remain accessible through the V1 adapter.

- [Soundpack V2 design](docs/DESIGN.md) and [device screenshots](docs/DESIGN.md#reusable-resource-management-ui)
- [Implementation and migration plan](docs/PLAN.md)
- [Archived V1 survey, decisions and measurements](docs/PLAN_V1.md)
- [docs/spikes.md](docs/spikes.md): the Phase 0 spike runbook and results.

| Manage a shared folder | Embed the Manager in another app | Browse a linked SoundFont |
| --- | --- | --- |
| <img src="docs/images/manager-add-folder.png" width="220" alt="Manager sharing an SFZ folder"> | <img src="docs/images/native-panel-folder.png" width="220" alt="Native sample hosting the Manager's SF2 folder form"> | <img src="docs/images/embedded-client-soundfont.png" width="220" alt="A client displaying the Sine Lead and Sine Pad presets"> |

See the [folder grant and import walkthrough](docs/DESIGN.md#from-folder-selection-to-a-playable-resource)
for the handoff between the client, Android and the provider.

## Modules

| Module | What it is |
| --- | --- |
| `soundpack-contract` | V2 discovery, filters, types, content URI layout, columns, `commons-soundpack://` identities, path rules, SF2 preset reader, SFZ reference scanner. Pure Kotlin. |
| `soundpack-provider-sdk` | Universal and V1 provider base classes, APK asset publishing and named metadata readers. |
| `soundpack-client` | `SoundpackBrowser` for V2 and V1, plus the original `SoundpackClient` for V1 discovery, catalog (and a live `Flow`), opening saved identities, prefetching an instrument's files (`PackSession.prefetch`), `materialize` for path-only engines. |
| `soundpack-native` | The C API for native engines (`soundpack.h`, `soundpack_host.h`), as a prefab package: entries with their metadata, sessions with file descriptors, mappings and prefetch, `materialize`, and linked folders. Pure C, so it needs no C++ runtime. |
| `soundpack-testkit` | `ProviderConformance` for V1 and `UniversalConformance` for V2, with controllable test providers. |
| `soundpack-host-core` | Linked folders without any UI toolkit: `FolderRegistry`, the folder index, `UniversalFolderProvider`, and a picker activity that links in one step. |
| `soundpack-host-ui` | Optional Compose folder management: `SoundpackFoldersScreen` / `SoundpackFoldersActivity` and the optional panel service. |
| `soundpack-ui-compose` | `SoundpackPicker`: every readable pack's entries as a tree. |
| `app` | The Soundpack Manager (`org.androidaudioplugin.soundpack.manager`): folders shared with every soundpack app. |
| `samples/` | One small pack APK per kind; `embedded-client`, an app with its own folders that also reads the hub; and `native-client`, which uses the C API from C++. |
| `spikes/` | Phase 0 throwaway APKs. |

## Build and test

All AAR modules read their version from `versions.soundpack` in
[`gradle/libs.versions.toml`](gradle/libs.versions.toml). Run
`./gradlew publishToMavenLocal` to publish the public `soundpack-*` libraries
under `org.androidaudioplugin.soundpack`. For example, use
`org.androidaudioplugin.soundpack:soundpack-client:<version>` in a client app.

```sh
./gradlew assembleDebug :soundpack-contract:testDebugUnitTest
```

The device tests read the sample packs through Binder, so install those first:

```sh
./gradlew :samples:sample-sfz-pack:installDebug :samples:sample-sf2-pack:installDebug :samples:sample-jsfx-pack:installDebug
```

```sh
./gradlew :soundpack-client:connectedDebugAndroidTest
```

To exercise the embedded panel, install the Manager and use an unlocked phone
with an English system picker. This test rotates the sample activity, opens the
picker and cancels without granting access.

```sh
./gradlew :app:installDebug :samples:native-client:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.androidaudioplugin.soundpack.sample.nativeclient.PanelUiTest#visiblePanelAndPicker \
  -Pandroid.testInstrumentationRunnerArguments.panelUi=true
```

To verify a real folder grant, put the sample `Sines.sf2` alone in a test folder
and link it through the Manager panel. Run the same command with
`PanelUiTest#readLinkedSoundFont` and
`-Pandroid.testInstrumentationRunnerArguments.panelPackId=<saf-id>` in place
of the class suffix and `panelUi` argument. Use the pack ID reported by
`/packs`. The test compares the bytes and checks that the native sample has no
persisted grant for that folder.

The embedded-folder tests drive the system folder picker (in English) and create a
20,000-file fixture in `/sdcard/Music/SoundpackLargeTest`. The fixture is kept between runs,
because creating it takes minutes:

```sh
./gradlew :samples:embedded-client:connectedDebugAndroidTest
```

```sh
adb shell rm -rf /sdcard/Music/SoundpackLargeTest
```

The hub tests (`HubGateTest`) need the hub installed first. They change the hub's state while
they run: they share a test folder and remove it again. They also read every folder already
shared as SFZ or SF2 there, to run the conformance checks. Prefer a device whose hub holds no personal folders. One of them uninstalls the hub,
so it runs only when asked:

```sh
./gradlew :app:installDebug
```

The C API tests need the sample SF2 pack. One of them links `/sdcard/Music/SoundpackNativeTest`
through the system folder picker (in English):

```sh
./gradlew :samples:native-client:connectedDebugAndroidTest
```

```sh
./gradlew :samples:embedded-client:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.allowHubUninstall=true
```

## Browse with Kotlin

Use the client library on an IO thread. Observe each source independently and
replace that source's pages when it changes. This example selects loops that
also carry the sample tag.

```kotlin
val browser = SoundpackBrowser(context)
val updates = browser.observe { source ->
    browser.packs(source).flatMap { pack ->
        browser.entries(pack, EntryQuery(usage = setOf("sample", "loop"), limit = 50))
    }
}
```

Each update has a source, a value or a failure. Use the next offset for another
page. A loading pack can already have usable entries. Save the selected item's
`identity.format()` and restore with `browser.open(identity)`. The
`PackSession` reads an entry independently of the full file list. Close the
session and its file descriptors after use.

For a SoundFont, list `browser.metadataProviders(pack)` and optionally collect
`browser.metadataFlow(item, "sf2.presets")`. A filename is enough to open
the SoundFont in a client that parses it itself.

The Compose `SoundpackPicker` takes a browser and an `EntryQuery`. It shows
matching entries in a [collapsible folder tree](docs/DESIGN.md#browsing-by-folder).
The first results are selectable while the remaining entries load automatically.
Entries start untagged. A type such as `sf2` is independent of tags such as
`drums`. Only users and publishers assign tags. In the Manager's **Browse**
tab, choose usage tags to narrow results across
providers. Select a file in a folder linked by the Manager and choose
[**Edit tags**](docs/DESIGN.md#filtering-and-editing-tags) to change just that file.

## Folders and types

Depend on `soundpack-host-core` and declare one private endpoint for all types.

```xml
<provider
    android:name="org.androidaudioplugin.soundpack.host.UniversalFolderProvider"
    android:authorities="${applicationId}.soundpack.local"
    android:exported="false" />
```

`FolderRegistry.link(tree, kinds, import)` persists a picker grant and queues
discovery. Use `add` for the original blocking workflow. To [restore a revoked grant](docs/DESIGN.md#recovering-folder-access),
launch `FolderRegistry.restoreAccessIntent(folder)`. Storage can be in place
or an offline copy. Assignment rules retain their original patterns, MIME types
and usage tags until the user applies the new rules. A whole-tree assignment
includes dependencies and all other non-hidden files in the folder.

For an indexed entry, call `FolderRegistry.entryTags(id, path)` on an IO thread
to read its inherited and effective tags. Pass the desired set to
`setEntryTags(id, path, usage)` or pass `null` to restore the folder defaults.
Compose hosts can use `EditEntryTagsButton(registry, item.identity)` from
`soundpack-host-ui` for the current picker selection.

`soundpack-host-ui` provides `SoundpackFoldersScreen` and
`SoundpackFoldersActivity`. For remote management, see the service and
activity declarations in [the Manager manifest](app/src/main/AndroidManifest.xml).
A foreground Android client resolves `ManagementTarget.resolve(context, source)`
on an IO thread and adds `ManagementPanel(activity, target, onUnavailable)` to
its layout when a service is available. The provider owns the picker and grant.
Use `target.launch(activity)` when only an activity is available. The native
sample demonstrates both options without Compose.

The Manager's Exports tab accepts an individual document exported by another
app. Confirm the published filename and resource type to create a shared offline
copy. Remove it in the same tab. The original URI stays out of the catalog.

## From native code

Depend on `soundpack-native`, enable `buildFeatures { prefab = true }`, and link it in CMake:

```cmake
find_package(soundpack-native REQUIRED CONFIG)
target_link_libraries(your-engine PRIVATE soundpack-native::soundpack)
```

Call `soundpack_init()` once, from a thread that has a `JNIEnv` (JUCE apps pass
`juce::getEnv()` and `juce::getAppContext()`). Every call may block on IPC, so never call one
from an audio thread. Use `soundpack_query` with UTF-8 JSON and release the
result with `soundpack_query_free`. Query `{"op":"sources"}`, then pass an
`authority` to `packs` or `types`. Add `pack_id` for `entries`,
`metadata-providers` or `metadata`. The header documents the additional filters.
`soundpack_open` resolves a saved identity and `soundpack_session_map` maps
one file. The original `soundpack_list_entries` API remains available for V1.
Use `soundpack_host.h` to register folders from native clients.

## Publishing a pack

Depend on `soundpack-provider-sdk`, keep assets uncompressed and declare a
single provider. See [the SFZ example](samples/sample-sfz-pack/src/main/AndroidManifest.xml)
for dual publication.

```xml
<provider
    android:name="org.androidaudioplugin.soundpack.sdk.UniversalAssetProvider"
    android:authorities="${applicationId}.soundpack"
    android:exported="true">
    <intent-filter>
        <action android:name="org.androidaudioplugin.soundpack.V2" />
    </intent-filter>
    <meta-data android:name="org.androidaudioplugin.soundpack#Packs"
        android:resource="@xml/soundpack_sfz" />
</provider>
```

```xml
<packs>
    <pack namespace="org.example" id="org.example.studio" revision="1"
        label="Studio" assetRoot="studio" kind="sfz" wholeTree="true">
        <entry path="Strings/main.sfz" />
        <entries pattern="Loops/*.wav" kind="sample" usage="sample loop" />
    </pack>
</packs>
```

Include `wholeTree` only for a deliberately shared dependency tree. Set a stable
namespace independent of the application ID. Declare `org.androidaudioplugin.soundpack#Replaces`
on the V2 provider only for fully mirrored legacy authorities. Its value lists
space-separated suffixes after `.soundpack.`, for example `sfz sf2 types`.
Omit any suffix with independent V1 content.
