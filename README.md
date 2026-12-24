<picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/main/resources/META-INF/pluginIcon_dark.svg">
  <img align="right" src="src/main/resources/META-INF/pluginIcon.svg" width="80" height="80" alt="">
</picture>

# Change Tree Stats

Change Tree Stats adds line counts to PhpStorm’s native VCS trees and to locally changed files in the Project view.

![Commit view with added and deleted line counts for each file, folder, and the entire changelist](docs/screenshots/commit.png)

## Install

Download the plugin ZIP from a GitHub release. In PhpStorm, choose **Settings → Plugins → ⚙ → Install Plugin from Disk** and select the ZIP. This release targets local PhpStorm 2026.3 (build 263) with the bundled Git plugin enabled.

## Views

Git is required. GitLab is optional. When GitLab is enabled, the plugin also shows line counts in Merge Requests. Commit, Git Log and the other Git views work with GitLab disabled.

| View | What the counts represent |
| --- | --- |
| Project | Local changes to tracked files, relative to their VCS base. |
| Commit | Full file changes, independent of selected checkboxes or partial commit hunks. |
| Push — Commits | Each outgoing commit and the combined diff for each repository. The total appears once the full list of commits is loaded. |
| Push — Files | Files and folders in the comparison selected in Push Commits. |
| Compare with Working Tree | The two revisions displayed by the IDE. **Swap branches** reverses the counts. |
| Git Log | Files changed in the selected comparison or commit. |
| GitLab Merge Requests | Added and deleted lines for the whole merge request or the selected commit, using Git revisions available locally. |
| Git staging area | HEAD → index under Staged, index → working tree under Unstaged. An untracked file is entirely added. |
| Shelf and Stashes | Added and removed lines in each shelf patch, or changes saved in the selected stash. |
| Other VCS change trees | Files and groups in native change trees, including those displayed in dialogs. |

![Project view with local line counts next to changed files](docs/screenshots/project.png)

Folder totals include collapsed descendants. Directories, Git submodule pointers, binary files, partial previews and unavailable revisions contribute no lines. Three-way staging conflicts have no single pair of revisions and receive no count. The plugin supports the local Swing VCS trees. Remote Development uses separate frontend models. When another plugin owns a tree's renderer, it keeps control of that tree.

## Settings

Open **Settings → Version Control → Change Tree Stats**.

- **Views** selects the locations independently.
- **Counts** switches between files only and files with folder totals. Zero counts can be hidden.
- **Colors** follows the editor color scheme’s added and deleted line markers by default. Select **Custom colors** to choose any two RGB colors. The initial swatches are green and red. Returning to the IDE palette preserves the custom pair.

![Change Tree Stats settings for views, folder totals, zero counts, and custom colors](docs/screenshots/settings.png)

Content is read in the background. A replacement counts as one deletion and one addition. LF and CRLF are equivalent. A missing final newline belongs to the last line.

## How the counts reach a row

[TreeBinding](src/main/java/dev/changetreestats/TreeBinding.java) groups model events on the UI thread and captures the final tree once per batch.
[TreeChange](src/main/java/dev/changetreestats/TreeChange.java) identifies the comparison for each file.
[TreeSnapshot](src/main/java/dev/changetreestats/TreeSnapshot.java) counts its lines in the background and adds each child’s counts to its parent.
The worker indexes nodes before reading revisions. The UI thread groups early notifications and checks them against that index before displaying the result. A label update for a Git object with a known count needs no new read. Structural changes and ambiguous notifications still trigger a full snapshot.

After the initial calculation, each affected row has its own 350 ms delay. [TreeCalculationQueue](src/main/java/dev/changetreestats/TreeCalculationQueue.java) limits each tree to two readers, even if an earlier read is still running after a model replacement or a tab has been hidden and reopened. A queued read gets a progress indicator only when it starts. Editing one file supersedes only that file’s pending result. The UI thread applies all ready rows and their ancestor totals together without waiting for slower files. Equal-width updates need only a repaint. If the IDE cancels a read, the previous counts stay visible during one delayed retry. A newer edit replaces that retry.

[TreePreview](src/main/java/dev/changetreestats/TreePreview.java) checks the structure of each replacement model before Swing measures its rows. It restores counts for unique matches and hides incomplete folder totals. During a batch of insertions and removals it updates the affected branches and their ancestors. The final snapshot reuses the comparisons resolved for the preview. A replacement native renderer picks up the current counts before its first paint.
[RowTotal](src/main/java/dev/changetreestats/RowTotal.java) accumulates counts for parent rows. Leaves use their file counts directly. During a refresh the previous counts stay visible while the worker retries an unavailable side once. A persistent failure leaves that file out of the total.
Comparisons identified by full Git object IDs reuse their results. A model rebuild reads working files and the staging area again and retries unavailable revisions. For comparisons of at least 8,192 characters on each side, the diff can skip matching blocks of complete lines. Workers check for cancellation between revision reads, during line processing and on either side of the IDE diff call.

In Push Commits, both panes share [one cache](src/main/java/dev/changetreestats/PushCache.java) for immutable Git comparisons while the dialog is open. Returning to a selection restores cached counts before the first paint. An unavailable revision gets one retry. If it is still missing, both panes hide affected totals until the next model refresh. Updating a repository keeps other repositories’ rows intact.

[ShelfPatches](src/main/java/dev/changetreestats/ShelfPatches.java) indexes each shelf patch once per calculation.
[FileUpdates](src/main/java/dev/changetreestats/FileUpdates.java) shares document and file system listeners between visible change trees and cached Project rows. The last consumer releases both listeners.
The [Project view](src/main/java/dev/changetreestats/ProjectFileStats.java) requests individual file counts as its rows are rendered, including changes in unsaved documents. It listens for VCS events before the first lookup. If an event interrupts that lookup, the plugin checks once more and defers further attempts to the UI queue.
Repeated decorations reuse the change while the file and document stamps match and the file has not been invalidated. An update with known paths leaves other cached rows valid. A change list update checks affected files, including both paths of a rename. Broad invalidations and status changes without file details recheck the cache. New lookups and VCS updates can release entries after five minutes of inactivity once the IDE has released the corresponding nodes.
A late VCS response cannot overwrite a newer check of the same file. If a query is interrupted, the next update retries only the unfinished files that still need a check. A temporarily unavailable revision can also be retried on the next update. Both views use [LineStyle](src/main/java/dev/changetreestats/LineStyle.java) for colors and zero counts.

On build 263, GitLab Merge Requests uses experimental APIs for the native review renderer and the selected Git revisions. Recheck that view when updating the supported IDE build.

## Build

Set `PHPSTORM_HOME` to the directory containing the installed IDE’s `lib` and `plugins` directories. Use its bundled JDK. On macOS:

```sh
export PHPSTORM_HOME="$HOME/Applications/PhpStorm.app/Contents"
export JAVA_HOME="$PHPSTORM_HOME/jbr/Contents/Home"
./gradlew build
```

On Linux the JDK is in `$PHPSTORM_HOME/jbr`. On Windows run `gradlew.bat build`. The installable ZIP is in `build/distributions/`.

## Performance and rendering

Run `./gradlew build bench` with the same SDK for the complete check. The `test` task in `build` covers rendering, recovery and Project view updates. The separate `bench` task runs only benchmark classes. Open `build/reports/tests/test/index.html` and `build/reports/tests/bench/index.html` for the local reports. The build workflow saves both HTML reports and XML results in the `benchmarks` artifact.

Headless Swing scenarios use the plugin’s timer and worker. They compare pixels during scrolling and measure the delay from the last edit to the first sampled frame with the new counts. The delay includes the 350 ms timer. For 1,000 row notifications, `median_us` covers the event handlers and `queued_us` includes the work queued on the UI thread before the timer fires. Assertions cover displayed results, revision reads, VCS queries and child lookups.

The bulk edit benchmark tracks worker submissions, UI publications and sampled frames for 100, 1,000 and 5,000 local edits. It compares sampled pixels against a freshly rendered reference. A separate measurement records UI thread allocations from the end of event handling until the readers block on content for a 5,000-file batch. The tree benchmark measures bytes allocated for the preview, snapshot and background calculation on 1,000, 10,000 and 50,000 files for both cached Git revisions and working copies. The first row lookup after calculation is measured separately in nanoseconds and allocated bytes on the UI thread. The measurements exclude the IDE’s input nodes and do not measure retained heap. Compare times and allocation medians on the same machine and SDK.

## GitHub releases and JetBrains Marketplace

The [build workflow](.github/workflows/build.yml) builds and verifies the plugin ZIP for pull requests and manual runs. The [release workflow](.github/workflows/release.yml) runs the same build on pushes to `main` or `master`.

To prepare a release, bump the version in [build.gradle](build.gradle) and add a matching heading (for example, `## 0.2.4`) to [CHANGELOG.md](CHANGELOG.md). Write each change as a single plain-text line starting with `- `. Gradle uses only that section for **What's New** in the IDE and JetBrains Marketplace and for the GitHub release notes saved beside the ZIP in `build/distributions/`. The build fails if the section is missing, duplicated, or empty.

After the pull request is merged into the default branch and the merged commit passes verification, the workflow tags that commit, attaches its ZIP to the GitHub release and publishes the same list of changes with a comparison link. The comparison starts at the previous version tag or, if that tag is missing, the commit before the push. Direct pushes and manual tags do not publish releases.

The workflow then submits the same ZIP to the stable channel of Change Tree Stats (plugin ID `37198`) for JetBrains review. Before the first submission, generate a token in **JetBrains Marketplace → My Tokens** and store it as the `JETBRAINS_MARKETPLACE_TOKEN` repository secret under **Settings → Secrets and variables → Actions**.

If submission fails, the GitHub release stays available. Check the version in Marketplace before rerunning the failed job. Only retry if the version is absent, since a timeout can occur after JetBrains accepts the upload.

## License

[MIT](LICENSE).
