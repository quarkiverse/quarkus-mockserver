package io.quarkiverse.mockserver.devservices;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DevServicesMockServerProcessorTest {

    @Test
    void defaultImageTagMatchesMockServerClientVersion() {
        String clientVersion = System.getProperty("mockserver-client.version");

        assertEquals("mockserver/mockserver:" + clientVersion,
                DevServicesMockServerProcessor.MOCKSERVER_IMAGE_NAME.asCanonicalNameString());
    }
}
