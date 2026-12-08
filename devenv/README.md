# devenv/: the developer workspace

A hidden workspace inside the SoundShare app for trying things (UI changes, HRTF work, …)
without touching the real app files. Two people can push at the same time without merge
conflicts, as long as each stays in their own files:

| Who | Edits |
|---|---|
| devenv owner | **only `devenv/**`** |
| app owner | everything else |

When an experiment is ready, the app owner moves it into the real app files.

## Opening it in the app

Tap the gear icon to open **Settings**, then tap the word **Settings** at the top **5 times
quickly** (each tap within 1.5 s of the last). The workspace opens as its own screen.

## Layout

```text
devenv/
  README.md                 this file
  dependencies.gradle.kts   extra libraries for devenv code (see below)
  src/main/java/com/example/soundshare/devenv/
    DevEnvironmentActivity.kt   entry point: keep this class name and package
    DevWorkspace.kt             the experiment list and the DevExperiments registry
    experiments/
      UiPlayground.kt           the app's components under light/dark/reduced motion
      hrtf/HrtfRenderer.kt      HrtfRenderer interface + SimpleBinauralRenderer placeholder
      hrtf/HrtfSandbox.kt       headphone test bench (noise bursts, direction sliders)
  src/main/res/values/dev_strings.xml
  src/test/java/…               unit tests (JUnit / Robolectric)
```

The code is compiled into the app module, so it can use everything in the app: the theme
(`SoundShareTheme`, `SoundShareThemeTokens`), components in `ui/components`, view models and
engines. Use them; don't edit them. To change one, copy it into devenv/, change the copy, and
show it in an experiment.

## Rules

1. **Stay in `devenv/`.** Don't edit files outside it, including `app/build.gradle.kts`,
   the manifest or the app's resources. If you need something changed there, ask the app owner.
2. **Package:** put code under `com.example.soundshare.devenv`.
3. **Resources:** prefix every name with `dev_` (`dev_strings.xml`, `dev_ic_foo.xml`,
   `R.string.dev_…`). devenv shares one resource namespace with the app, so an unprefixed
   name can clash with one of the app's.
4. **Keep `DevEnvironmentActivity`** at `com.example.soundshare.devenv.DevEnvironmentActivity`.
   The app opens it by that name and the manifest declares it. If it's missing, the app
   still builds but the 5 taps do nothing.
5. **Keep it compiling.** devenv builds as part of the app, so a compile error here breaks
   everyone's build. Before pushing, run:

   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```

## Adding an experiment

1. Create `src/main/java/com/example/soundshare/devenv/experiments/MyThing.kt`:

   ```kotlin
   object MyThing {
       val experiment = DevExperiment(
           id = "my-thing",
           title = "My thing",
           summary = "One line about it.",
           content = { MyThingScreen() },
       )
   }
   ```

2. Add `MyThing.experiment` to `DevExperiments.all` in `DevWorkspace.kt`.

## Adding a library

Add it to `devenv/dependencies.gradle.kts` (configuration names are quoted strings there):

```kotlin
dependencies {
    "implementation"("group:artifact:1.2.3")
}
```

## HRTF

`experiments/hrtf/` has the starting point:

- `HrtfRenderer` renders mono to left and right ears at an azimuth and elevation. It keeps
  its state between blocks.
- `SimpleBinauralRenderer` is a placeholder spherical-head model: a time difference
  (Woodworth) and a level difference between the ears. It models left/right only.
  `SimpleBinauralRendererTest` checks it.
- `HrtfSandbox` plays noise bursts through any `HrtfRenderer` with direction sliders. Use
  headphones.

To try a real HRTF, implement `HrtfRenderer` (for example, convolution with measured HRIRs
from a SOFA file, with the data under `src/main/res/raw/dev_…` or `src/main/assets/dev/…`)
and pass it to `HrtfPreviewPlayer` in `HrtfSandbox.kt`.

The app's audio engine is Rust (`rust/`), which is the app owner's area. Prototype in Kotlin
here first. Moving HRTF into the engine is done by the app owner when an experiment is merged.

## Handing an experiment over

When something works, tell the app owner which experiment and files. They move the code
into the real app files, then remove it from devenv/ (or you do) in a later push.
