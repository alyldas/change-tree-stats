package dev.changetreestats;

import com.intellij.mock.MockApplication;
import com.intellij.mock.MockProject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.impl.CoreProgressManager;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.SimpleColoredComponent;
import git4idea.GitRevisionNumber;
import java.awt.Component;
import java.awt.image.BufferedImage;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellRenderer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

abstract class TreeTestFixture {
    final CountDownLatch cancelled = new CountDownLatch(1);
    final CountDownLatch reading = new CountDownLatch(1);
    final CountDownLatch resume = new CountDownLatch(1);
    final LinkedBlockingQueue<Boolean> published = new LinkedBlockingQueue<>();
    final SimpleColoredComponent cell = new SimpleColoredComponent();
    final Disposable disposable = Disposer.newDisposable();
    MockProject project;
    JTree tree;
    TreeBinding binding;
    private final TreeCalculationQueue.Readers readers = new TreeCalculationQueue.Readers();
    final AtomicInteger jobs = new AtomicInteger();
    final AtomicInteger modalPublications = new AtomicInteger();
    int keys;
    final Set<Object> rendered = new HashSet<>();

    @BeforeEach
    void startApplication() {
        var app = new MockApplication(disposable) {
            @Override
            public Future<?> executeOnPooledThread(Runnable task) {
                jobs.incrementAndGet();
                return super.executeOnPooledThread(() -> {
                    try {
                        task.run();
                    } catch (ProcessCanceledException stopped) {
                        cancelled.countDown();
                    }
                });
            }

            @Override
            public void invokeLater(Runnable action, ModalityState state, Condition<?> expired) {
                modalPublications.incrementAndGet();
                invokeLater(action, expired);
            }

            @Override
            public void invokeLater(Runnable action, Condition<?> expired) {
                SwingUtilities.invokeLater(() -> {
                    if (!expired.value(null)) {
                        action.run();
                        published.add(true);
                    }
                });
            }
        };
        ApplicationManager.setApplication(app, disposable);
        app.registerService(ProgressManager.class, new CoreProgressManager());
        project = new MockProject(null, disposable);
    }

    @AfterEach
    void stopApplication() throws Exception {
        resume.countDown();
        SwingUtilities.invokeAndWait(() -> {
            if (binding != null) {
                binding.close();
            }
        });
        Disposer.dispose(disposable);
    }

    void bind(ChangesBrowserNode<?> root, Map<TreeChange.Key, RevisionStats> saved) {
        tree = new JTree(new DefaultTreeModel(root));
        tree.setRowHeight(26);
        tree.setSize(520, 52);
        cell.setFont(tree.getFont());
        tree.setCellRenderer(renderer());
        attach(saved);
    }

    void attach(Map<TreeChange.Key, RevisionStats> saved) {
        var options = new StatsSettings.Options();
        options.useCustomColors = true;
        binding = new TreeBinding(tree, project, StatsView.COMMIT, unused -> true, options, saved, readers, null);
        tree.expandRow(0);
    }

    void awaitPublication() throws InterruptedException {
        assertNotNull(published.poll(10, TimeUnit.SECONDS), "Timed out waiting for background publication");
    }

    String labelAt(int row) {
        var node = (ChangesBrowserNode<?>) tree.getPathForRow(row).getLastPathComponent();
        tree.getCellRenderer().getTreeCellRendererComponent(
                tree, node, false, tree.isExpanded(row), node.isLeaf(), row, false);
        return cell.getCharSequence(false).toString();
    }

    TreeCellRenderer renderer() {
        return (t, value, selected, expanded, leaf, row, focus) -> {
            rendered.add(value);
            cell.clear();
            cell.append(leaf ? "file" : "group");
            return cell;
        };
    }

    int[] frame() {
        return frame(tree);
    }

    static int[] frame(JTree target) {
        return paint(target, 520, 52);
    }

    static int[] paint(Component target, int width, int height) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            target.paint(graphics);
        } finally {
            graphics.dispose();
        }
        return image.getRGB(0, 0, width, height, null, 0, width);
    }

    final class GitFile extends SimpleContentRevision {
        GitFile(int index) {
            super("line", new LocalFilePath("/file" + index + ".txt", false), new GitRevisionNumber("a".repeat(40)));
        }

        @Override
        public VcsRevisionNumber getRevisionNumber() {
            keys++;
            return super.getRevisionNumber();
        }
    }

    static LocalFilePath textFile(String path) {
        return new LocalFilePath(path, false) {
            @Override
            public FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }
        };
    }

    class WorkingFile extends CurrentContentRevision {
        volatile boolean edited;
        volatile String text = "line\n".repeat(101);
        int reads;

        WorkingFile() {
            this("/edit.txt");
        }

        WorkingFile(String path) {
            super(textFile(path));
        }

        @Override
        public VirtualFile getVirtualFile() {
            return null;
        }

        @Override
        public String getContent() {
            reads++;
            if (!edited) {
                return "one\ntwo";
            }
            String content = text;
            reading.countDown();
            try {
                assertTrue(resume.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return content;
        }
    }

    static class FileNode extends ChangesBrowserNode<Change> {
        FileNode(ContentRevision revision) {
            super(new Change(null, revision));
        }

        @Override
        public String getTextPresentation() {
            return "file";
        }
    }
}
