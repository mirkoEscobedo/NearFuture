import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;

/** Test-only API registry for resolving the real Sound constants. */
public final class AcceptanceRegistry implements RegistryAccess {
    private final Map<NamespacedKey, Sound> sounds = new HashMap<>();

    @Override
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return registry(type == Sound.class);
    }

    @Override
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
        return registry(key == RegistryKey.SOUND_EVENT);
    }

    @SuppressWarnings("unchecked")
    private <T extends Keyed> Registry<T> registry(boolean soundRegistry) {
        return Qualification.typed(Registry.class, (proxy, method, args) -> {
            if (soundRegistry && (method.getName().equals("get") || method.getName().equals("getOrThrow"))) {
                return sounds.computeIfAbsent((NamespacedKey) args[0], this::sound);
            }
            return Qualification.objectMethod(proxy, method, args);
        });
    }

    private Sound sound(NamespacedKey key) {
        return Qualification.typed(Sound.class, (proxy, method, args) -> {
            if (method.getName().equals("getKey") || method.getName().equals("key")) {
                return key;
            }
            return Qualification.objectMethod(proxy, method, args);
        });
    }
}
