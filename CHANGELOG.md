# Changelog

## 0.2.7

- Fixed an error when previewing PHP quick fixes such as “Surround with try/catch” in PhpStorm.

## 0.2.6

- Added counts of inserted and deleted lines to outgoing commits, files and folders in Push Commits.
- Added a net line count for each repository once all outgoing commits have loaded.
- Added separate settings for the commit and file trees in Push Commits.

## 0.2.5

- Kept file and folder counts visible while editing, reopening tabs and refreshing large change trees.
- Added one automatic retry when the IDE interrupts a line count.
- Reduced background work for large edits and repeated Git comparisons.
- Fixed missing or stale counts in the Project view when version control updates overlap.

## 0.2.4

- Added a dedicated plugin icon for light and dark themes.
- Updated the plugin description with supported views and customization options.
- Added links to documentation, source code, and issue tracking.

## 0.2.3

- Stabilized line counts in the Commit view when the IDE rebuilds the change tree.
- Made GitLab support optional so other Git views work with the GitLab plugin disabled.

## 0.2.2

- Kept file counts visible while reopened views refresh.
- Reduced redundant diff calculations.

## 0.2.1

- Removed dependencies on internal IDE APIs in Git Log and Shelf.

## 0.2.0

- Added line counts for entire GitLab merge requests and individual commits.

## 0.1.0

- Added line counts to PhpStorm’s VCS change trees and locally changed files in the Project view.
