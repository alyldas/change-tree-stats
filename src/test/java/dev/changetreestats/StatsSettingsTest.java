package dev.changetreestats;

import com.intellij.util.xmlb.XmlSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsSettingsTest {
    @Test
    void onlyChangesInTreeVisibilityRequireScanningWindows() {
        var current = new StatsSettings.Options();
        var next = new StatsSettings.Options();
        next.showZeroCounts = false;
        next.showFolderTotals = false;
        next.useCustomColors = true;
        next.disabledViews.add(StatsView.PROJECT);
        assertFalse(current.changesTreeViews(next));

        next.disabledViews.add(StatsView.COMMIT);
        assertTrue(current.changesTreeViews(next));
        assertTrue(next.changesTreeViews(current));
    }

    @Test
    void onlyVisibleProjectChangesRequireRefreshingProjectRows() {
        var current = new StatsSettings.Options();
        var next = new StatsSettings.Options();
        next.disabledViews.add(StatsView.LOG);
        next.showFolderTotals = false;
        next.addedRgb = 0;
        assertFalse(current.changesProjectRows(next));
        next.useCustomColors = true;
        assertTrue(current.changesProjectRows(next));
        next.disabledViews.add(StatsView.PROJECT);
        assertTrue(current.changesProjectRows(next));
        current.disabledViews.add(StatsView.PROJECT);
        assertFalse(current.changesProjectRows(next));
    }

    @Test
    void restoresSavedOptionsIntoTheSettingsUsedByOpenViews() {
        var settings = new StatsSettings();
        var current = settings.getState();
        var saved = new StatsSettings.Options();
        saved.disabledViews.add(StatsView.COMMIT);
        saved.disabledViews.add(StatsView.GITLAB_MERGE_REQUESTS);
        saved.showZeroCounts = false;
        saved.addedRgb = 0x042B9C;
        saved.deletedRgb = 0x7406AF;

        // Exercise the same XML boundary as a restart of the IDE.
        var xml = XmlSerializer.serialize(saved);
        settings.loadState(XmlSerializer.deserialize(xml, StatsSettings.Options.class));

        assertFalse(current.shows(StatsView.COMMIT));
        assertFalse(current.shows(StatsView.GITLAB_MERGE_REQUESTS));
        assertTrue(current.shows(StatsView.OTHER));
        assertFalse(current.showZeroCounts);
        assertTrue(current.shows(StatsView.COMPARE));
        assertTrue(current.showFolderTotals);
        assertFalse(current.useCustomColors);
        assertEquals(0x042B9C, current.addedRgb);
        assertEquals(0x7406AF, current.deletedRgb);
    }
}
