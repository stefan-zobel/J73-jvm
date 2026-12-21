package org.j73.spi;

import java.util.List;
import java.util.ServiceLoader;

/** Finds the registered engines. */
public final class Engines {

    private Engines() {}

    /** All engines registered with {@link ServiceLoader}, in name order. */
    public static List<J73Engine> all() {
        return ServiceLoader.load(J73Engine.class).stream().map(ServiceLoader.Provider::get)
                .sorted(java.util.Comparator.comparing(J73Engine::name)).toList();
    }

    /** The engines that offer the capability. */
    public static List<J73Engine> with(J73Engine.Capability capability) {
        return all().stream().filter(e -> e.capabilities().contains(capability)).toList();
    }
}
