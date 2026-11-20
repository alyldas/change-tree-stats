package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diff.impl.patch.PatchHunk;
import com.intellij.openapi.diff.impl.patch.PatchLine;
import com.intellij.openapi.diff.impl.patch.TextFilePatch;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ShelfPatchesTest {
    @Test
    void matchesTheFirstPatchByItsOriginalName() {
        var rename = new TextFilePatch(StandardCharsets.UTF_8);
        rename.setBeforeName("old.php");
        rename.setAfterName("new.php");
        var duplicate = new TextFilePatch(StandardCharsets.UTF_8);
        duplicate.setBeforeName("old.php");
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());

        var patches = ShelfPatches.index(List.of(rename, duplicate), progress);

        assertEquals(1, patches.size());
        assertSame(rename, patches.get("old.php"));
    }

    @Test
    void shelfTotalsCountOnlyPatchEdits() {
        var patch = new TextFilePatch(StandardCharsets.UTF_8);
        var hunk = new PatchHunk(0, 2, 0, 3);
        hunk.addLine(new PatchLine(PatchLine.Type.CONTEXT, "same"));
        hunk.addLine(new PatchLine(PatchLine.Type.REMOVE, "old"));
        hunk.addLine(new PatchLine(PatchLine.Type.ADD, "new"));
        hunk.addLine(new PatchLine(PatchLine.Type.ADD, "extra"));
        patch.addHunk(hunk);

        var stats = ShelfPatches.countEdits(patch, new EmptyProgressIndicator(ModalityState.nonModal()));

        assertEquals(new LineStats(2, 1), stats);
    }
}
