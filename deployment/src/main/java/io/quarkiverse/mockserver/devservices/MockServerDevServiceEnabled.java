package io.quarkiverse.mockserver.devservices;

import java.util.function.BooleanSupplier;

public class MockServerDevServiceEnabled implements BooleanSupplier {

    MockServerBuildTimeConfig config;

    @Override
    public boolean getAsBoolean() {
        return config.defaultDevService().devservices().enabled();
    }
}
