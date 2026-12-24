package fr.palawi.playerdatarescue.testmod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes the item registry of the running server answer for {@link TestModes#REMOVED_ITEM}, as it
 * would once the mod that owns it is back. A real second item would change the registries the
 * vanilla join client is told about, so the id becomes a second name of an existing item.
 */
final class ItemReinstaller {
    private static final Logger LOGGER = LoggerFactory.getLogger("pdrtest");

    private ItemReinstaller() {}

    /**
     * Fields are found by their content, since their names differ per loader and per mapping.
     *
     * @param location the existing item as the registry's maps by location know it
     * @param key the existing item as the registry's maps by resource key know it
     */
    static void alias(Object registry, Object location, Object removedLocation, Object key, Object removedKey) {
        int changed = 0;
        try {
            for (Class<?> type = registry.getClass(); type != Object.class; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    if (field.getType().getName().equals("net.minecraftforge.registries.ForgeRegistry")) {
                        field.setAccessible(true);
                        changed += aliasInForge(field.get(registry), location, removedLocation);
                    } else if (Map.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        changed += add(field.get(registry), location, removedLocation);
                        changed += add(field.get(registry), key, removedKey);
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("pdrtest: cannot change the item registry", e);
        }
        if (changed == 0) {
            throw new IllegalStateException("pdrtest: no map of the item registry knows " + location);
        }
        LOGGER.info("{}{} exists again, as {}", TestModes.LOG_PREFIX, removedLocation, location);
    }

    private static int aliasInForge(Object forgeRegistry, Object location, Object removedLocation)
            throws ReflectiveOperationException {
        Field aliases = forgeRegistry.getClass().getDeclaredField("aliases");
        aliases.setAccessible(true);
        put(aliases.get(forgeRegistry), removedLocation, location);
        return 1;
    }

    private static int add(Object map, Object existing, Object added) {
        if (map == null || !((Map<?, ?>) map).containsKey(existing)) {
            return 0;
        }
        put(map, added, ((Map<?, ?>) map).get(existing));
        return 1;
    }

    @SuppressWarnings("unchecked")
    private static void put(Object map, Object key, Object value) {
        ((Map<Object, Object>) map).put(key, value);
    }
}
