# Contributing to Change Tree Stats

## Report a problem or suggest a feature

Search existing issues before opening a new one. Use the bug report or feature request form.
For a counting problem, include a small example with the file contents before and after the edit.
Mention which Git revisions or staging states you compared. The [view reference](README.md#views)
explains what each counter measures.

Report suspected vulnerabilities through the [private reporting process](SECURITY.md).

## Submit a change

1. Fork the repository and create a branch from `main`.
2. Keep the change focused. For a bug fix, include a regression test where practical.
3. Follow the [build instructions](README.md#build) and run `./gradlew build` for code changes.
4. For a UI change, install the ZIP in a local IDE and check the affected view with sample files.
   For documentation changes, check the links and examples.
5. Open a pull request against `main`. Explain the result and how you verified it.

The `build` check must pass and review conversations must be resolved before the owner can squash and merge.
Leave the plugin version unchanged unless the pull request is intended to [publish a release](README.md#github-releases-and-jetbrains-marketplace).
