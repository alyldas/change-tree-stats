package dev.changetreestats;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.messages.Topic;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializerUtil;
import java.util.HashSet;
import java.util.Set;

@Service
@State(name = "ChangeTreeStats", storages = @Storage("changeTreeStats.xml"))
public final class StatsSettings implements PersistentStateComponent<StatsSettings.Options> {
    public static final class Options {
        // New views are enabled by default, even when an existing settings file is loaded.
        public Set<StatsView> disabledViews = new HashSet<>();

        public boolean showFolderTotals = true;
        public boolean showZeroCounts = true;
        public boolean useCustomColors;
        public int addedRgb = 0x238636;
        public int deletedRgb = 0xDA3633;

        public boolean shows(StatsView view) {
            return !disabledViews.contains(view);
        }

        boolean sameAs(Options other) {
            return disabledViews.equals(other.disabledViews) && showFolderTotals == other.showFolderTotals
                    && showZeroCounts == other.showZeroCounts && useCustomColors == other.useCustomColors
                    && addedRgb == other.addedRgb && deletedRgb == other.deletedRgb;
        }

        boolean changesTreeViews(Options other) {
            for (var view : StatsView.values()) {
                if (view != StatsView.PROJECT && shows(view) != other.shows(view)) {
                    return true;
                }
            }
            return false;
        }

        boolean changesProjectRows(Options other) {
            boolean visible = shows(StatsView.PROJECT);
            if (visible != other.shows(StatsView.PROJECT)) {
                return true;
            }
            boolean paletteChanged = useCustomColors != other.useCustomColors
                    || useCustomColors && (addedRgb != other.addedRgb || deletedRgb != other.deletedRgb);
            return visible && (showZeroCounts != other.showZeroCounts || paletteChanged);
        }
    }

    public interface Listener {
        Topic<Listener> TOPIC = Topic.create("Change tree statistics settings", Listener.class);

        void settingsChanged(boolean treeViewsChanged, boolean projectRowsChanged);
    }

    private final Options options = new Options();
    private volatile boolean initialized;

    static StatsSettings getInstance() {
        return ApplicationManager.getApplication().getService(StatsSettings.class);
    }

    static Options options() {
        return getInstance().getState();
    }

    @Override
    public Options getState() {
        return options;
    }

    @Override
    public void loadState(Options state) {
        if (options.sameAs(state)) {
            return;
        }
        boolean treeViewsChanged = options.changesTreeViews(state);
        boolean projectRowsChanged = options.changesProjectRows(state);
        XmlSerializerUtil.copyBean(state, options);
        if (initialized) {
            var app = ApplicationManager.getApplication();
            UIUtil.invokeLaterIfNeeded(() -> app.getMessageBus().syncPublisher(Listener.TOPIC)
                    .settingsChanged(treeViewsChanged, projectRowsChanged));
        }
    }

    @Override
    public void initializeComponent() {
        initialized = true;
    }
}
