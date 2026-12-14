package dev.changetreestats;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** Two readers per tree, including cancelled reads still inside a content provider. */
final class TreeCalculationQueue {
    private static final int MAX_READERS = 2;
    private final Project project;
    private final Runnable flush;
    private final Readers readers;
    private final ArrayList<Runnable> completed = new ArrayList<>();

    TreeCalculationQueue(Project project, Readers readers, Runnable flush) {
        this.project = project;
        this.readers = readers;
        this.flush = flush;
    }

    <T> Read<T> add(Function<ProgressIndicator, T> compute, BiConsumer<Read<T>, T> publish) {
        var request = new Read<>(compute, publish);
        readers.add(request);
        return request;
    }

    // The queued work doubles as its cancellation handle. Only running reads need an indicator.
    final class Read<T> implements Runnable {
        private final Function<ProgressIndicator, T> compute;
        private final BiConsumer<Read<T>, T> publish;
        private EmptyProgressIndicator progress;
        private boolean cancelled;
        private boolean interrupted;

        private Read(Function<ProgressIndicator, T> compute, BiConsumer<Read<T>, T> publish) {
            this.compute = compute;
            this.publish = publish;
        }

        synchronized void cancel() {
            cancelled = true;
            if (progress != null) {
                progress.cancel();
            }
        }

        synchronized boolean interruptedByPlatform() {
            return interrupted && !cancelled;
        }

        @Override
        public void run() {
            T result = null;
            try {
                synchronized (this) {
                    if (cancelled) {
                        return;
                    }
                    progress = new EmptyProgressIndicator();
                }
                result = ProgressManager.getInstance().runProcess(() -> compute.apply(progress), progress);
            } catch (ProcessCanceledException stopped) {
                interrupted = true;
                throw stopped;
            } finally {
                // A platform cancellation must still release the row on the EDT.
                T value = result;
                complete(() -> publish.accept(this, value));
            }
        }
    }

    synchronized void clear() {
        readers.clear();
        completed.clear();
    }

    void start() {
        readers.start();
    }

    // Closing a binding drops queued work. Blocked reads keep their slots until they return.
    // Publications always belong to the binding that requested the read.
    static final class Readers {
        private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
        private int running;

        synchronized void add(Runnable read) {
            waiting.add(read);
        }

        synchronized void clear() {
            waiting.clear();
        }

        synchronized void start() {
            int count = Math.min(MAX_READERS - running, waiting.size());
            for (int i = 0; i < count; i++) {
                running++;
                ApplicationManager.getApplication().executeOnPooledThread(this::run);
            }
        }

        private synchronized Runnable poll() {
            return waiting.poll();
        }

        private void run() {
            try {
                Runnable next;
                while ((next = poll()) != null) {
                    next.run();
                }
            } finally {
                synchronized (this) {
                    running--;
                    start();
                }
            }
        }
    }

    private void complete(Runnable action) {
        synchronized (this) {
            completed.add(action);
            if (completed.size() > 1) {
                return;
            }
        }
        ApplicationManager.getApplication().invokeLater(this::publish, project.getDisposed());
    }

    private void publish() {
        Runnable[] batch;
        synchronized (this) {
            batch = completed.toArray(Runnable[]::new);
            completed.clear();
        }
        for (var action : batch) {
            action.run();
        }
        flush.run();
    }
}
