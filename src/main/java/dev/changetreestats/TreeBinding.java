package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.util.ui.tree.TreeModelAdapter;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.TreeModelEvent;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreeModel;

/** Owns the calculation and renderer for one visible tree. Mutable fields belong to the EDT. */
final class TreeBinding extends TreeModelAdapter {
    // A one-shot timer can stop running while its callback is still in the EDT queue.
    private enum Scheduled { NONE, MODEL, CALCULATION }

    private static final int DELAY_MS = 350;
    private final JTree tree;
    private final Project project;
    private final StatsView view;
    private final PushCache pushCache;
    private final Timer debounce = new Timer(DELAY_MS, event -> calculate());
    private final RendererBinding presentation;
    private final PropertyChangeListener modelListener = this::modelReplaced;
    // A row can appear under more than one path. Each comparison has one deadline and one reader.
    private final LinkedHashMap<Integer, Long> pending = new LinkedHashMap<>();
    private final Map<Integer, TreeCalculationQueue.Read<RevisionStats>> active = new HashMap<>();

    private final TreeCalculationQueue calculations;
    private final Map<Integer, RevisionStats> edits = new HashMap<>();

    private Set<Object> earlyRows;
    private TreePreview preview;
    private TreeSnapshot snapshot;
    private TreeSnapshot.Counts counts;
    private Map<TreeChange.Key, RevisionStats> lastFiles;
    private TreeCalculationQueue.Read<TreeSnapshot.Counts> job;
    private Scheduled scheduled = Scheduled.NONE;
    // Allow one retry per external edit or model, never a loop on a failing provider.
    private boolean retriedInitial;
    private final BitSet retriedRows = new BitSet();

    TreeBinding(ChangesTree tree, StatsView view, Map<TreeChange.Key, RevisionStats> lastFiles,
            TreeCalculationQueue.Readers readers, PushCache pushCache) {
        this(tree, tree.getProject(), view, view::acceptsRenderer, StatsSettings.options(), lastFiles, readers, pushCache);
    }

    TreeBinding(
            JTree tree,
            Project project,
            StatsView view,
            Predicate<TreeCellRenderer> isNative,
            StatsSettings.Options options,
            Map<TreeChange.Key, RevisionStats> lastFiles,
            TreeCalculationQueue.Readers readers,
            PushCache pushCache) {
        this.tree = tree;
        this.pushCache = pushCache;
        this.project = project;
        this.view = view;
        var modality = view == StatsView.PUSH_FILES ? ModalityState.stateForComponent(tree) : null;
        calculations = new TreeCalculationQueue(project, readers, modality, this::publishEdits);
        this.lastFiles = lastFiles;
        presentation = new RendererBinding(tree, isNative, options, this::reloadModel);
        debounce.setRepeats(false);
        tree.addPropertyChangeListener("model", modelListener);
        if (tree.getModel() != null) {
            tree.getModel().addTreeModelListener(this);
        }
        reloadModel();
    }

    private void reloadModel() {
        queueModelRefresh(0, true);
    }

    private void modelReplaced(PropertyChangeEvent event) {
        if (event.getOldValue() instanceof TreeModel oldModel) {
            oldModel.removeTreeModelListener(this);
        }
        if (event.getNewValue() instanceof TreeModel newModel) {
            newModel.addTreeModelListener(this);
        }
        reloadModel();
    }

    @Override
    protected void process(TreeModelEvent event, EventType type) {
        Object[] children = null;
        if (type == EventType.NodesChanged) {
            children = event.getChildren();
            if (presentation.isResize(event, children)) {
                return;
            }
        } else if (preview != null && (type == EventType.NodesInserted || type == EventType.NodesRemoved)
                && event.getTreePath().getLastPathComponent() instanceof ChangesBrowserNode<?> parent
                && preview.changeChildren(parent, event.getChildren(), type == EventType.NodesInserted)) {
            presentation.childrenChanged(preview);
            return;
        }

        boolean activeRead = counts != null || job != null || scheduled == Scheduled.CALCULATION;
        if (activeRead && snapshot != null && !snapshot.indexed() && children != null && children.length > 0) {
            // Validate these rows together once the worker has built the index.
            if (earlyRows == null) {
                earlyRows = Collections.newSetFromMap(new IdentityHashMap<>());
            }
            Collections.addAll(earlyRows, children);
            return;
        }
        var update = snapshot == null ? TreeSnapshot.RowUpdate.REBUILD
                : snapshot.checkRows(visibleRoot(), children, counts);
        if (!activeRead || update.needsSnapshot()) {
            queueModelRefresh(DELAY_MS, update.rebuildPreview());
        } else if (!update.paths().isEmpty()) {
            filesChanged(update.paths());
        }
    }

    void filesChanged(Set<String> paths) {
        // A scheduled first read will already see edits made before it starts.
        if (snapshot == null || scheduled == Scheduled.MODEL
                || (counts == null && job == null && scheduled == Scheduled.CALCULATION)) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DELAY_MS);
        boolean affected = false;
        for (String path : paths) {
            for (int index : snapshot.rowsFor(path)) {
                affected = true;
                retriedRows.clear(index);
                pending.putLast(index, deadline);
                var running = active.get(index);
                if (running != null) {
                    running.cancel();
                }
            }
        }
        if (!affected || job != null) {
            return;
        }
        if (counts != null) {
            startReadyEdits();
        } else {
            retriedInitial = false;
            retryCalculation();
        }
    }

    private void queueModelRefresh(int delay, boolean rebuildPreview) {
        if (scheduled != Scheduled.MODEL) {
            cancelCalculations();
            scheduled = Scheduled.MODEL;
            debounce.setInitialDelay(delay);
            SwingUtilities.invokeLater(this::refreshModel);
        } else if (delay == 0) {
            debounce.setInitialDelay(0);
        }

        // Swing may measure replacement nodes before the queued refresh runs.
        if (!rebuildPreview) {
            return;
        }
        snapshot = null;
        var root = visibleRoot();
        boolean hasPreview = !lastFiles.isEmpty() || (pushCache != null && !pushCache.isEmpty());
        preview = root != null && hasPreview ? new TreePreview(project, root, view, lastFiles, pushCache) : null;
        if (root != null) {
            presentation.preview(preview == null ? Map.of() : preview.rows());
        }
    }

    private ChangesBrowserNode<?> visibleRoot() {
        TreeModel model = tree.getModel();
        return presentation.canDecorate() && model != null && model.getRoot() instanceof ChangesBrowserNode<?> root
                ? root : null;
    }

    private void refreshModel() {
        if (scheduled != Scheduled.MODEL) {
            return;
        }
        scheduled = Scheduled.NONE;
        var root = visibleRoot();
        var current = preview;
        preview = null;
        if (root == null) {
            snapshot = null;
            return;
        }
        snapshot = current == null ? new TreeSnapshot(project, root, view) : current.snapshot();
        if (current != null) {
            // Repaint same-width totals together after the batch of model events.
            tree.repaint();
        }
        scheduleCalculation();
    }

    private void cancelCalculations() {
        debounce.stop();
        scheduled = Scheduled.NONE;
        earlyRows = null;
        counts = null;
        pending.clear();
        retriedInitial = false;
        retriedRows.clear();
        calculations.clear();
        active.values().forEach(TreeCalculationQueue.Read::cancel);
        active.clear();
        edits.clear();
        if (job != null) {
            job.cancel();
        }
        job = null;
    }

    private void scheduleCalculation() {
        scheduled = Scheduled.CALCULATION;
        debounce.restart();
    }

    private void retryCalculation() {
        debounce.setInitialDelay(DELAY_MS);
        scheduleCalculation();
    }

    private void calculate() {
        if (scheduled != Scheduled.CALCULATION) {
            return;
        }
        scheduled = Scheduled.NONE;
        if (snapshot == null || !presentation.canDecorate()) {
            return;
        }
        if (counts != null) {
            startReadyEdits();
            return;
        }
        var input = snapshot;
        var previous = lastFiles;
        pending.clear();
        job = calculations.add(progress -> input.calculate(progress, previous, pushCache), this::publishSnapshot);
        calculations.start();
    }

    private void publishSnapshot(TreeCalculationQueue.Read<TreeSnapshot.Counts> request, TreeSnapshot.Counts result) {
        if (job != request) {
            return;
        }
        job = null;
        if (result != null) {
            showCounts(result);
        } else if (earlyRows != null) {
            reloadModel();
        } else if (!pending.isEmpty() || (request.interruptedByPlatform() && !retriedInitial)) {
            retriedInitial = pending.isEmpty();
            retryCalculation();
        }
    }

    private void publishEdits() {
        if (!edits.isEmpty()) {
            var changed = snapshot.apply(counts, edits);
            edits.clear();
            presentation.rowsChanged(changed);
        }
        if (!pending.isEmpty() && counts != null) {
            startReadyEdits();
        }
    }

    private void startReadyEdits() {
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var edit = iterator.next();
            int index = edit.getKey();
            if (active.containsKey(index)) {
                continue;
            }
            long remaining = edit.getValue() - System.nanoTime();
            if (remaining > 0) {
                // Renewing one file moves it to the end. Earlier deadlines never move with it.
                debounce.setInitialDelay((int) Math.ceilDiv(remaining, 1_000_000L));
                scheduleCalculation();
                break;
            }
            iterator.remove();
            var input = snapshot;
            var read = calculations.add(progress -> input.recount(progress, index), (request, result) -> {
                if (!active.remove(index, request) || pending.containsKey(index)) {
                    return;
                }
                if (result != null) {
                    edits.put(index, result);
                } else if (request.interruptedByPlatform() && !retriedRows.get(index)) {
                    retriedRows.set(index);
                    pending.putLast(index, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DELAY_MS));
                }
            });
            active.put(index, read);
        }
        calculations.start();
    }

    private void showCounts(TreeSnapshot.Counts result) {
        if (earlyRows != null) {
            // These notifications predate all reads. Only a changed comparison invalidates the result.
            Object[] children = earlyRows.toArray();
            earlyRows = null;
            if (snapshot.checkRows(visibleRoot(), children, result).needsSnapshot()) {
                reloadModel();
                return;
            }
        }
        // A full calculation still owns the other files. Keep the preview for newer edits.
        if (!pending.isEmpty()) {
            snapshot.keepPending(result, pending.keySet(), lastFiles);
        }
        counts = result;
        // Preserve the last file counts through a temporary loading model.
        if (snapshot.hasFiles()) {
            lastFiles = result.files();
        }
        presentation.update(result.rows());
    }

    void updatePresentation() {
        presentation.refreshSettings();
    }

    Map<TreeChange.Key, RevisionStats> close() {
        preview = null;
        cancelCalculations();
        tree.removePropertyChangeListener("model", modelListener);
        presentation.close();
        if (tree.getModel() != null) {
            tree.getModel().removeTreeModelListener(this);
        }
        return lastFiles;
    }
}
