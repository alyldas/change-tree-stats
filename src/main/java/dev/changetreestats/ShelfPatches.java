package dev.changetreestats;

import com.intellij.openapi.diff.impl.patch.PatchSyntaxException;
import com.intellij.openapi.diff.impl.patch.TextFilePatch;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChange;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One shelf can store thousands of file changes in a single patch on disk. */
final class ShelfPatches {
    private final Project project;
    private final ProgressIndicator progress;
    private final Map<Path, Map<String, TextFilePatch>> byPatchFile = new HashMap<>();

    ShelfPatches(Project project, ProgressIndicator progress) {
        this.project = project;
        this.progress = progress;
    }

    LineStats statsFor(ShelvedChange change) {
        var patches = byPatchFile.computeIfAbsent(change.getPatchPath(), this::load);
        var patch = patches.get(change.getBeforePath());
        return patch == null ? null : countEdits(patch, progress);
    }

    private Map<String, TextFilePatch> load(Path path) {
        try {
            return index(ShelveChangesManager.loadPatches(project, path, new CommitContext()), progress);
        } catch (IOException | PatchSyntaxException unavailable) {
            // A shelf can be removed while the tree is still visible.
            return Map.of();
        }
    }

    static Map<String, TextFilePatch> index(List<TextFilePatch> patches, ProgressIndicator progress) {
        Map<String, TextFilePatch> byOriginalPath = new HashMap<>();
        for (var patch : patches) {
            progress.checkCanceled();
            // PhpStorm matches the first original path, including for a renamed file.
            byOriginalPath.putIfAbsent(patch.getBeforeName(), patch);
        }
        return byOriginalPath;
    }

    static LineStats countEdits(TextFilePatch patch, ProgressIndicator progress) {
        long added = 0;
        long deleted = 0;
        for (var hunk : patch.getHunks()) {
            progress.checkCanceled();
            for (var line : hunk.getLines()) {
                switch (line.getType()) {
                    case ADD -> added++;
                    case REMOVE -> deleted++;
                }
            }
        }
        return new LineStats(added, deleted);
    }
}
