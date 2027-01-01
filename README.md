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
| <img src="docs/images/manager-add-folder.png" width="220" alt="Manager asking what the new folder contains"> | <img src="docs/images/native-panel-folder.png" width="220" alt="Native sample hosting the Manager's SF2 folder form"> | <img src="docs/images/embedded-client-soundfont.png" width="220" alt="A client displaying the Sine Lead and Sine Pad presets"> |

See the [folder grant and import walkthrough](docs/DESIGN.md#from-folder-selection-to-a-playable-resource)
for the handoff between the client, Android and the provider.

## Modules

| Module | What it is |
| --- | --- |
| `soundpack-common` | Kotlin and C APIs for discovery, browsing, publishing and managing folders. Includes the protocol definitions, metadata readers, JNI bridge and Prefab headers. |
| `soundpack-ui-compose` | Optional `SoundpackPicker`, `SoundpackSelector`, folder and type management, tag editing and the embedded panel service. |
| `soundpack-testkit` | `ProviderConformance` for V1 and `UniversalConformance` for V2, with controllable test providers. |
| `app` | The Soundpack Manager (`org.androidaudioplugin.soundpack.manager`): folders shared with every soundpack app. |
| `samples/` | One small pack APK per kind; `embedded-client`, an app with its own folders that also reads the hub; and `native-client`, which uses the C API from C++. |
| `spikes/` | Phase 0 experiments, excluded by default. See the [runbook](docs/spikes.md#build-and-install). |

Only application modules include the shared launcher artwork and license from
[`shared/app/`](shared/app/). Each app declares its icon in its own manifest.

## Build and test

Only the public `soundpack-*` libraries use `versions.soundpack` from
[`gradle/libs.versions.toml`](gradle/libs.versions.toml) and ship as AARs in CI.
Run `./gradlew publishToMavenLocal` to publish them
under `org.androidaudioplugin.soundpack`. Kotlin and C++ consumers use the same
`org.androidaudioplugin.soundpack:soundpack-common:<version>` dependency.
Both optional libraries bring in `soundpack-common` transitively. Use
`soundpack-testkit` in `androidTestImplementation` for device tests.

When upgrading from the split AARs, replace the contract, client, provider,
folder and native dependencies with `soundpack-common`. Replace both Compose
dependencies with `soundpack-ui-compose`. Kotlin imports and C header names
stay the same. Update the [CMake package and target](#from-native-code) as well.

```sh
./gradlew assembleDebug testDebugUnitTest
```

The device tests read the sample packs through Binder, so install those first:

```sh
./gradlew :samples:sample-sfz-pack:installDebug :samples:sample-sf2-pack:installDebug :samples:sample-jsfx-pack:installDebug
```

```sh
./gradlew :soundpack-common:connectedDebugAndroidTest :soundpack-testkit:connectedDebugAndroidTest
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

Use `SoundpackBrowser` from `soundpack-common` on an IO thread. Observe each source independently and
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

### Embedding a selector in a plugin

Use `SoundpackSelector` in a Compose activity or service-hosted view. Keep the
browser stable across recompositions. This example assumes the app declares
the [private folder provider](#folders-and-types) and supplies its own loader
and parameter controls.

```kotlin
SoundpackSelector(
    browser = browser,
    query = EntryQuery(type = "sfz"),
    onLoad = { identity -> instrument.load(identity.format()) },
    modifier = Modifier.fillMaxSize(),
    placeholder = "Select instrument",
    manageFolders = true,
) {
    InstrumentControls()
}
```

The selector runs `onLoad` on `Dispatchers.IO` and accepts one load at a time.
Without controls below it, the tree is always visible. With controls it opens on
demand. Return `true` to update the label and collapse the tree. A failed load keeps the
previous selection and shows an error. The controls leave composition during
loading and folder editing. Keep instrument state outside the controls.

**Folders** opens the app's folder list inline. **Add folder** there goes straight to
the system picker, using the query's type or the first type matching its extensions. **Done** returns to the selector. Omit
`manageFolders` for a read-only browser. See the
[foreground picker requirements](docs/DESIGN.md#plugin-selectors) for hosted views.

## Folders and types

Depend on `soundpack-common` and declare one private endpoint for all types.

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
Compose apps can use `EditEntryTagsButton(registry, item.identity)` from
`soundpack-ui-compose` for the current picker selection.

`soundpack-ui-compose` provides `SoundpackFoldersScreen` and
`SoundpackFoldersActivity`. For remote management, see the service and
activity declarations in [the Manager manifest](app/src/main/AndroidManifest.xml).
A foreground Android client resolves `ManagementTarget.resolve(context, source)`
on an IO thread and adds `ManagementPanel(activity, target, onUnavailable)` to
its layout when a service is available. The provider owns the picker and grant.
Use `target.launch(activity)` when only an activity is available. The native
sample demonstrates both options without Compose.

The Manager's **Files** tab accepts an individual document exported by another
app. Confirm the published filename and resource type to create a shared offline
copy. Remove it in the same tab. The original URI stays out of the catalog.

The Manager's **URIs** tab gives files URIs that don't depend on where a download
was extracted, and [exports and imports them](docs/DESIGN.md#give-a-file-its-uri).
Apps with their own UI can use `FolderRegistry.uriMappings()` and
`updateUriMappings(put, remove)`, and `UriMapping.encode` and `decode` for the file.

## From native code

Depend on `soundpack-common`, enable `buildFeatures { prefab = true }`, and link it in CMake:

```cmake
find_package(soundpack-common REQUIRED CONFIG)
target_link_libraries(your-engine PRIVATE soundpack-common::soundpack)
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

Depend on `soundpack-common`, keep assets uncompressed and declare a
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
