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

[TreeBinding](src/main/java/dev/changetreestats/TreeBinding.java) captures the visible tree on the UI thread.
[TreeChange](src/main/java/dev/changetreestats/TreeChange.java) identifies the comparison for each file.
[TreeSnapshot](src/main/java/dev/changetreestats/TreeSnapshot.java) counts its lines in the background and adds each child’s counts to its parent.
A file edit refreshes the affected leaves. A replacement tree starts a new snapshot because the IDE may have changed either side of the comparison.
When a view reopens or its rows are rebuilt, uniquely matching files keep their last counts until the comparison finishes. Folder totals reappear once every comparable child is accounted for.

[ShelfPatches](src/main/java/dev/changetreestats/ShelfPatches.java) indexes each shelf patch once per calculation.
The [Project view](src/main/java/dev/changetreestats/ProjectFileStats.java) requests individual file counts as its rows are rendered, including changes in unsaved documents.

On build 263, GitLab Merge Requests uses experimental APIs for the native review renderer and the selected Git revisions. Recheck that view when updating the supported IDE build.

## Build

Set `PHPSTORM_HOME` to the directory containing the installed IDE’s `lib` and `plugins` directories. Use its bundled JDK. On macOS:

```sh
export PHPSTORM_HOME="$HOME/Applications/PhpStorm.app/Contents"
export JAVA_HOME="$PHPSTORM_HOME/jbr/Contents/Home"
./gradlew build
```

On Linux the JDK is in `$PHPSTORM_HOME/jbr`. On Windows run `gradlew.bat build`. The installable ZIP is in `build/distributions/`.

## GitHub releases and JetBrains Marketplace

The [build workflow](.github/workflows/build.yml) builds and verifies the plugin ZIP for pull requests and manual runs. The [release workflow](.github/workflows/release.yml) runs the same build on pushes to `main` or `master`.

To prepare a release, bump the version in [build.gradle](build.gradle) and add a matching heading (for example, `## 0.2.4`) to [CHANGELOG.md](CHANGELOG.md). Write each change as a single plain-text line starting with `- `. Gradle uses only that section for **What's New** in the IDE and JetBrains Marketplace. The build fails if the section is missing, duplicated, or empty.

After the pull request is merged into the default branch and the merged commit passes verification, the workflow tags that commit, attaches its ZIP to the GitHub release and generates GitHub release notes. Direct pushes and manual tags do not publish releases.

The workflow then submits the same ZIP to the stable channel of Change Tree Stats (plugin ID `37198`) for JetBrains review. Before the first submission, generate a token in **JetBrains Marketplace → My Tokens** and store it as the `JETBRAINS_MARKETPLACE_TOKEN` repository secret under **Settings → Secrets and variables → Actions**.

If submission fails, the GitHub release stays available. Check the version in Marketplace before rerunning the failed job. Only retry if the version is absent, since a timeout can occur after JetBrains accepts the upload.

## License

[MIT](LICENSE).
