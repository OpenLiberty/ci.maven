package io.openliberty.guides.esa.health;

import javax.annotation.PostConstruct;
import javax.enterprise.context.ApplicationScoped;

/**
 * Holds the state reported by the readiness health check.
 */
@ApplicationScoped
public class ServiceState {

    private volatile boolean ready;

    @PostConstruct
    void init() {
        ready = true;
    }

    public boolean isReady() {
        return ready;
    }
}
