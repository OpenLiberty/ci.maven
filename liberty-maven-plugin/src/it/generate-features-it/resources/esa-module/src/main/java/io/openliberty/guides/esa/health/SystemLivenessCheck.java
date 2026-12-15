package io.openliberty.guides.esa.health;

import javax.enterprise.context.ApplicationScoped;

import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Liveness;

/**
 * Liveness check: reports DOWN when the JVM is almost out of heap so that
 * the platform restarts the container.
 */
@Liveness
@ApplicationScoped
public class SystemLivenessCheck implements HealthCheck {

    private static final double MAX_HEAP_USAGE = 0.90;

    @Override
    public HealthCheckResponse call() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        double usage = (double) used / rt.maxMemory();

        HealthCheckResponseBuilder builder = HealthCheckResponse.named("system-liveness")
                .withData("heapUsedBytes", used)
                .withData("heapMaxBytes", rt.maxMemory());
        return (usage < MAX_HEAP_USAGE ? builder.up() : builder.down()).build();
    }
}
