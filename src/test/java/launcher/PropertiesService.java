package launcher;

import java.util.HashMap;
import org.spongepowered.asm.service.*;

@SuppressWarnings("unchecked")
public final class PropertiesService implements IGlobalPropertyService {
    private record Key(String name) implements IPropertyKey {}
    private final HashMap<IPropertyKey, Object> values = new HashMap<>();
    public IPropertyKey resolveKey(String name) { return new Key(name); }
    public <T> T getProperty(IPropertyKey key) { return (T) values.get(key); }
    public void setProperty(IPropertyKey key, Object value) { values.put(key, value); }
    public <T> T getProperty(IPropertyKey key, T fallback) { return (T) values.getOrDefault(key, fallback); }
    public String getPropertyString(IPropertyKey key, String fallback) {
        return String.valueOf(values.getOrDefault(key, fallback));
    }
}
