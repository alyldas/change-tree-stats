package dev.changetreestats;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeViewDiffRequestProcessor;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.savedPatches.SavedPatchesProvider;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcsUtil.VcsUtil;
import git4idea.index.ContentVersion;
import git4idea.index.GitStageDiffUtilKt;
import git4idea.index.ui.GitFileStatusNode;
import java.util.Set;

/** The comparison represented by one file in a native changes tree. */
record TreeChange(ContentRevision before, ContentRevision after, Key key) {
    sealed interface Key permits RevisionPair, ShelfKey {}
    private record ShelfKey(ShelvedChange change) implements Key {}

    static TreeChange from(Object value, Project project, boolean unversioned, MergeRequestSupport review) {
        Object payload = value instanceof ChangeViewDiffRequestProcessor.Wrapper wrapper
                ? wrapper.getUserObject() : value;
        if (payload instanceof ShelvedChange shelf) {
            return new TreeChange(null, null, new ShelfKey(shelf));
        }
        Change change = switch (value) {
            case Change file -> file;
            case GitFileStatusNode file -> stagedChange(project, file);
            case SavedPatchesProvider.ChangeObject saved -> saved.asChange();
            case null, default -> review == null ? null : review.resolveChange(value, project);
        };
        ContentRevision before = change == null ? null : change.getBeforeRevision();
        ContentRevision after = change == null ? null : change.getAfterRevision();
        if (change == null && unversioned) {
            FilePath path = switch (value) {
                case VirtualFile file -> VcsUtil.getFilePath(file);
                case FilePath file -> file;
                case null, default -> null;
            };
            if (path != null && !path.isDirectory()) {
                after = CurrentContentRevision.create(path);
            }
        }
        if ((before == null && after == null) || RevisionStats.hasNoText(before) || RevisionStats.hasNoText(after)) {
            return null;
        }
        return new TreeChange(before, after, RevisionPair.of(before, after));
    }

    private static Change stagedChange(Project project, GitFileStatusNode file) {
        var root = file.getRoot();
        var status = file.getStatus();
        return switch (file.getKind()) {
            case STAGED -> GitStageDiffUtilKt.createChange(
                    project, root, status, ContentVersion.HEAD, ContentVersion.STAGED);
            case UNSTAGED, UNTRACKED -> GitStageDiffUtilKt.createChange(
                    project, root, status, ContentVersion.STAGED, ContentVersion.LOCAL);
            default -> null;
        };
    }

    LineStats count(ShelfPatches shelves) {
        return key instanceof ShelfKey shelf ? shelves.statsFor(shelf.change()) : RevisionStats.compare(before, after);
    }

    boolean affectedBy(Set<String> paths) {
        return isEdited(before, paths) || isEdited(after, paths);
    }

    private static boolean isEdited(ContentRevision revision, Set<String> paths) {
        return revision instanceof CurrentContentRevision && paths.contains(revision.getFile().getPath());
    }
}
