package org.blackhuhu.commandsystem.subsystem.database.construction;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Site;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionProtocol.*;

/** 消息和发布由客户端主线程串行处理。 */
public final class ConstructionClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConstructionClient.class);
    private final Supplier<Tag> binding;
    private final Map<UUID, Snapshot> sites = new LinkedHashMap<>();
    private final DirtyListeners listeners = new DirtyListeners();
    private Tag tag;
    private ResourceKey<Level> dimension;
    private long revision;
    private boolean modified;
    private List<Site> published = List.of();

    public ConstructionClient(Supplier<Tag> binding) {
        this.binding = binding;
    }

    public synchronized List<Site> visible(DirtyMarkTransfer dirty) {
        listeners.add(dirty);
        return binding.get() == tag ? published : List.of();
    }

    public synchronized void reset() {
        tag = null;
        dimension = null;
        revision = 0;
        sites.clear();
        publish();
    }

    private void checkBinding() {
        var current = binding.get();
        if (tag == current) return;
        reset();
        tag = current;
    }

    public synchronized void receive(DataObject packet) {
        checkBinding();
        if (tag == null) return;
        try {
            if (!tag.equals(Tag.from(packet))) return;
            UUID id = packet.get("job", UUID.class);
            long version = packet.getLong("revision");
            String op = packet.getString("op");
            if (version <= revision) return;
            if (SITE.equals(op)) {
                sites.put(id, site(packet, id, version));
            } else if (REMOVE.equals(op)) {
                sites.remove(id);
            } else return;
            revision = version;
            modified = true;
        } catch (RuntimeException failure) {
            LOGGER.warn("忽略无效的工地数据", failure);
        }
    }

    public synchronized void tick(ResourceKey<Level> world) {
        checkBinding();
        boolean changed = modified || dimension != world;
        dimension = world;
        if (changed) publish();
    }

    private void publish() {
        modified = false;
        var next = sites.values().stream().filter(site -> site.dimension() == dimension).<Site>map(site -> site).toList();
        if (!next.equals(published)) {
            published = next;
            listeners.markDirty();
        }
    }
}
