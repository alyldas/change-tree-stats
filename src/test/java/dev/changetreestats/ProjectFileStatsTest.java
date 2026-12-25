package dev.changetreestats;

import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils;
import com.intellij.mock.MockApplication;
import com.intellij.mock.MockFileDocumentManagerImpl;
import com.intellij.mock.MockProject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.MockDocumentEvent;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.impl.EditorFactoryImpl;
import com.intellij.openapi.editor.impl.ImaginaryEditor;
import com.intellij.openapi.editor.impl.event.EditorEventMulticasterImpl;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.impl.CoreProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListListener;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.LightVirtualFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.GlobalScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectFileStatsTest {
    private final Disposable disposable = Disposer.newDisposable();
    private ProjectFileStats stats;
    private FileUpdates updates;
    private MockProject project;

    @BeforeEach
    void startApplication() {
        var app = new MockApplication(disposable);
        ApplicationManager.setApplication(app, disposable);
        app.registerService(CoroutineScope.class, GlobalScope.INSTANCE);
        app.registerService(EditorFactory.class, new EditorFactoryImpl(GlobalScope.INSTANCE));
        app.registerService(FileDocumentManager.class, new MockFileDocumentManagerImpl(
                Key.create("testDocument"), DocumentImpl::new));
        app.registerService(ProgressManager.class, new CoreProgressManager());
        project = new MockProject(null, disposable);
        updates = new FileUpdates(project);
        project.registerService(FileUpdates.class, updates);
        stats = new ProjectFileStats(project);
        Disposer.register(disposable, stats);
    }

    @AfterEach
    void stopApplication() {
        Disposer.dispose(disposable);
    }

    @Test
    void ignoresDocumentAndVfsEventsWithoutAFile() {
        cacheFiles(1);
        updates.documentChanged(new MockDocumentEvent(new DocumentImpl("text"), 0));
        updates.after(List.of(new MissingFileEvent()));
    }

    @Test
    void ignoresIntentionPreviewInBothViews() {
        var changes = cacheFiles(1);
        var file = changes.keySet().iterator().next();
        var paths = new ArrayList<Set<String>>();
        updates.watchTrees(paths::add);
        var document = FileDocumentManager.getInstance().getDocument(file);
        var event = new MockDocumentEvent(document, 0);
        var editor = new ImaginaryEditor(project, document);
        IntentionPreviewUtils.previewSession(editor, () -> updates.documentChanged(event));
        assertTrue(paths.isEmpty());
        assertSame(changes.get(file), cachedChange(file));
    }

    @Test
    void routesDocumentAndContentChangesToBothViews() {
        var changes = cacheFiles(1);
        var file = changes.keySet().iterator().next();
        var paths = new ArrayList<Set<String>>();
        updates.watchTrees(paths::add);
        var document = FileDocumentManager.getInstance().getDocument(file);
        updates.documentChanged(new MockDocumentEvent(document, 0));
        var queries = new ArrayList<VirtualFile>();
        Function<VirtualFile, Change> query = changed -> {
            queries.add(changed);
            return changes.get(changed);
        };
        stats.refreshChanges(query);
        var event = new VFileContentChangeEvent(null, file, 1, 2, false);
        var vfs = project.getMessageBus().syncPublisher(VirtualFileManager.VFS_CHANGES);
        vfs.after(List.of(event, event));
        stats.refreshChanges(query);
        assertEquals(List.of(file, file), queries);
        var expected = Set.of(file.getPath());
        assertEquals(List.of(expected, expected), paths);

        updates.watchTrees(null);
        vfs.after(List.of(event));
        stats.refreshChanges(query);
        assertEquals(3, queries.size());
        assertEquals(2, paths.size());
    }

    private int listenerCount() {
        var events = (EditorEventMulticasterImpl) EditorFactory.getInstance().getEventMulticaster();
        var listeners = events.getListeners().get(DocumentListener.class);
        return listeners == null ? 0 : listeners.size();
    }

    @Test
    void sharesSubscriptionsOnlyWhileNeeded() {
        int initial = listenerCount();
        cacheFiles(1);
        int projectOnly = listenerCount() - initial;
        updates.watchTrees(paths -> {});
        int both = listenerCount() - initial;
        updates.watchTrees(null);
        assertEquals(1, listenerCount() - initial);
        stats.clear();
        int disabled = listenerCount() - initial;
        assertEquals(1, projectOnly);
        assertEquals(1, both);
        assertEquals(0, disabled);

        updates.watchTrees(paths -> {});
        cacheFiles(1);
        stats.clear();
        assertEquals(1, listenerCount() - initial);
        updates.watchTrees(null);
        assertEquals(initial, listenerCount());
    }

    @Test
    void retriesAnInterruptedProjectReadOnTheNextVcsUpdate() throws InterruptedException {
        var file = new LightVirtualFile("file.txt", PlainTextFileType.INSTANCE, "text");
        var path = textPath(file);
        var reads = new AtomicInteger();
        var started = new CountDownLatch(1);
        var revision = new SimpleContentRevision("text", path, "revision") {
            @Override
            public String getContent() {
                if (reads.incrementAndGet() == 1) {
                    started.countDown();
                    throw new ProcessCanceledException();
                }
                return "text";
            }
        };
        var change = new Change(null, revision);
        stats.lookup(null, file, ignored -> change);
        assertTrue(started.await(5, TimeUnit.SECONDS));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        LineStats result;
        do {
            Thread.sleep(10);
            stats.refreshChanges(ignored -> change);
            result = stats.lookup(null, file, ignored -> change).counts();
        } while (result == null && System.nanoTime() < deadline);
        assertEquals(new LineStats(1, 0), result);
        assertEquals(2, reads.get());
    }

    private static LocalFilePath textPath(VirtualFile file) {
        return new LocalFilePath(file.getPath(), false) {
            @Override
            public VirtualFile getVirtualFile() {
                return file;
            }

            @Override
            public FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }
        };
    }

    private static Change replacement(Change original) {
        var path = original.getAfterRevision().getFile();
        return new Change(null, new SimpleContentRevision("updated", path, "next"));
    }

    private Map<VirtualFile, Change> cacheFiles(int size) {
        var changes = new HashMap<VirtualFile, Change>();
        for (int i = 0; i < size; i++) {
            var file = new LightVirtualFile("p" + i + ".txt", PlainTextFileType.INSTANCE, "text");
            var path = textPath(file);
            var change = new Change(null, new SimpleContentRevision("a\0b", path, "r"));
            changes.put(file, change);
            stats.lookup(null, file, ignored -> change);
        }
        return changes;
    }

    @Test
    void retriesOnlyUnfinishedQueriesAfterAnInterruptedVcsUpdate() {
        var changes = cacheFiles(3);
        var completed = new HashSet<VirtualFile>();
        stats.allChangeListsMappingsChanged();
        assertThrows(ProcessCanceledException.class, () -> stats.refreshChanges(file -> {
            if (!completed.isEmpty()) {
                throw new ProcessCanceledException();
            }
            completed.add(file);
            return changes.get(file);
        }));
        var remaining = new HashSet<>(changes.keySet());
        remaining.removeAll(completed);
        var retried = new HashSet<VirtualFile>();
        stats.refreshChanges(file -> {
            retried.add(file);
            return changes.get(file);
        });
        assertEquals(remaining, retried);
    }

    private Change cachedChange(VirtualFile file) {
        var row = stats.lookup(null, file, ignored -> {
            throw new AssertionError("Unexpected VCS query for " + file.getPath());
        });
        return row.change();
    }

    @Test
    void reusesCachedChangesAcrossRepeatedDecorations() {
        var changes = cacheFiles(128);
        for (int pass = 0; pass < 100; pass++) {
            changes.forEach((file, change) -> assertSame(change, cachedChange(file)));
        }
    }

    @Test
    void rechecksProjectRowOnReplacementRemovalAndFileEdits() {
        var changes = cacheFiles(1);
        var file = changes.keySet().iterator().next();
        var original = changes.get(file);
        var replacement = replacement(original);
        stats.changesAdded(List.of(replacement), null);
        assertSame(replacement, stats.lookup(null, file, ignored -> replacement).change());
        stats.fileChanged(file);
        assertSame(original, stats.lookup(null, file, ignored -> original).change());
        stats.changesRemoved(List.of(original), null);
        assertNull(stats.lookup(null, file, ignored -> null));
        stats.refreshChanges(ignored -> null);
        assertNull(stats.lookup(null, file, ignored -> null));
    }

    @Test
    void reusesTheVerifiedReplacementUntilAnotherEdit() {
        var changes = cacheFiles(2);
        var file = changes.keySet().iterator().next();
        var original = changes.get(file);
        var replacement = replacement(original);
        stats.changesAdded(List.of(replacement), null);
        stats.refreshChanges(ignored -> replacement);
        assertSame(replacement, cachedChange(file));

        stats.changesRemoved(List.of(replacement), null);
        stats.refreshChanges(ignored -> original);
        stats.fileChanged(file);
        var afterEdit = stats.lookup(null, file, ignored -> null);
        assertNull(afterEdit);
    }

    @Test
    void ignoresAStaleLookupAfterRemoval() {
        var changes = cacheFiles(1);
        var file = changes.keySet().iterator().next();
        stats.allChangeListsMappingsChanged();
        assertNull(stats.lookup(null, file, target -> {
            stats.refreshChanges(ignored -> null);
            return changes.get(target);
        }));
        assertNull(stats.lookup(null, file, ignored -> null));
    }

    @Test
    void reusesUnaffectedRowsAfterATargetedUpdate() {
        var changes = cacheFiles(128);
        var file = changes.keySet().iterator().next();
        var queries = new ArrayList<VirtualFile>();
        stats.changesMoved(List.of(changes.get(file)), null, null);
        stats.changeListChanged(null);
        stats.refreshChanges(target -> {
            queries.add(target);
            return changes.get(target);
        });
        assertEquals(List.of(file), queries);
        changes.forEach((target, change) -> assertSame(change, cachedChange(target)));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"правка документа, false", "перенос в другой список изменений, true"})
    void preservesLookupWhenAnotherFileChanges(String scenario, boolean moved) {
        var changes = cacheFiles(3);
        var files = changes.keySet().iterator();
        var target = files.next();
        var other = files.next();
        var next = replacement(changes.get(target));
        stats.fileChanged(target);
        var row = stats.lookup(null, target, ignored -> {
            if (moved) {
                stats.changesMoved(List.of(changes.get(other)), null, null);
            } else {
                stats.fileChanged(other);
            }
            return next;
        });
        assertSame(next, row.change());
    }

    @Test
    void keepsANewerChangeInvalidDuringRefresh() {
        var changes = cacheFiles(3);
        var file = changes.keySet().iterator().next();
        var original = changes.get(file);
        var next = replacement(original);
        stats.changesMoved(List.of(original), null, null);
        stats.refreshChanges(target -> {
            stats.changesAdded(List.of(next), null);
            return changes.get(target);
        });
        var row = stats.lookup(null, file, ignored -> next);
        assertSame(next, row.change());
    }

    @Test
    void observesRemovalDuringTheFirstProjectLookup() {
        var file = new LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "text");
        var removed = new Change(null, new SimpleContentRevision("text", textPath(file), "old"));
        var events = project.getMessageBus().syncPublisher(ChangeListListener.TOPIC);
        var queries = new AtomicInteger();
        var row = stats.lookup(null, file, ignored -> {
            if (queries.incrementAndGet() == 1) {
                events.changesRemoved(List.of(removed), null);
                return removed;
            }
            return null;
        });
        assertNull(row);
        assertNull(stats.lookup(null, file, ignored -> null));
    }

    @Test
    void rechecksANewFileWhenAnotherFileMovesDuringLookup() {
        var other = cacheFiles(1).values().iterator().next();
        var file = new LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "text");
        var change = new Change(null, new SimpleContentRevision("text", textPath(file), "new"));
        var queries = new AtomicInteger();
        var row = stats.lookup(null, file, ignored -> {
            if (queries.incrementAndGet() == 1) {
                stats.changesMoved(List.of(other), null, null);
                stats.refreshChanges(target -> other);
            }
            return change;
        });
        assertEquals(2, queries.get());
        assertSame(change, row.change());
        assertSame(change, cachedChange(file));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"очистка кэша, true, 1", "непрерывные события VCS, false, 2"})
    void boundsFirstLookupRetries(String scenario, boolean clear, int expectedQueries) {
        var file = new LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "text");
        var change = new Change(null, new SimpleContentRevision("text", textPath(file), "old"));
        var queries = new AtomicInteger();
        var row = stats.lookup(null, file, ignored -> {
            assertTrue(queries.incrementAndGet() <= expectedQueries);
            if (clear) {
                stats.clear();
            } else {
                stats.changesRemoved(List.of(change), null);
            }
            return change;
        });
        assertNull(row);
        assertEquals(expectedQueries, queries.get());
        assertNull(stats.lookup(null, file, ignored -> null));
    }

    @Test
    void keepsBothResultsWhenFirstLookupsOverlap() {
        var changes = cacheFiles(2);
        var files = changes.keySet().iterator();
        var first = files.next();
        var second = files.next();
        stats.clear();
        var row = stats.lookup(null, first, file -> {
            stats.lookup(null, second, changes::get);
            return changes.get(file);
        });
        assertSame(changes.get(first), row.change());
        assertSame(changes.get(second), stats.lookup(null, second, ignored -> null).change());
    }

    @Test
    void ignoresRemovalFromAnOlderRefreshThatFinishesLast() {
        var changes = cacheFiles(3);
        var file = changes.keySet().iterator().next();
        var original = changes.get(file);
        stats.changesMoved(List.of(original), null, null);
        stats.refreshChanges(target -> {
            stats.changesMoved(List.of(original), null, null);
            stats.refreshChanges(changes::get);
            return null;
        });
        assertSame(original, cachedChange(file));
    }

    @Test
    void checksOnlyTheChangedProjectFile() {
        var changes = cacheFiles(128);
        var targets = changes.values().iterator();
        var target = targets.next();
        var queries = new AtomicInteger();
        Function<VirtualFile, Change> query = file -> {
            queries.incrementAndGet();
            return changes.get(file);
        };
        stats.changesAdded(List.of(target), null);
        stats.changesMoved(List.of(target), null, null);
        stats.changeListChanged(null);
        stats.refreshChanges(query);
        assertEquals(1, queries.getAndSet(0));
        stats.refreshChanges(query);
        assertEquals(0, queries.get());

        var rename = new Change(target.getAfterRevision(), targets.next().getAfterRevision());
        stats.changesRemoved(List.of(rename), null);
        stats.refreshChanges(query);
        assertEquals(2, queries.getAndSet(0));

        stats.changedFileStatusChanged();
        stats.refreshChanges(query);
        assertEquals(128, queries.getAndSet(0));
        stats.evictIdle(System.nanoTime() + TimeUnit.MINUTES.toNanos(6));
        stats.allChangeListsMappingsChanged();
        stats.refreshChanges(query);
        assertEquals(0, queries.get());
    }

    private static final class MissingFileEvent extends VFileEvent {
        MissingFileEvent() {
            super(null);
        }

        @Override
        public VirtualFile getFile() {
            return null;
        }

        @Override
        public VirtualFileSystem getFileSystem() {
            throw new AssertionError("Missing files need no file system lookup");
        }

        @Override
        protected String computePath() {
            return "/missing";
        }

        @Override
        public boolean isValid() {
            return false;
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }
}
