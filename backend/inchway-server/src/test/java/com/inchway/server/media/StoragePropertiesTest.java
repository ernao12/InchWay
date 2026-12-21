package com.inchway.server.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class StoragePropertiesTest {

    @Test
    void presignEndpointFallsBackToInternalEndpointWhenBlank() {
        StorageProperties noPublic = new StorageProperties(
                "http://rustfs:9000", null, "us-east-1", "k", "s",
                "inchway-raw", "inchway-public", Duration.ofMinutes(15), true);
        StorageProperties blankPublic = new StorageProperties(
                "http://rustfs:9000", "   ", "us-east-1", "k", "s",
                "inchway-raw", "inchway-public", Duration.ofMinutes(15), true);
        StorageProperties withPublic = new StorageProperties(
                "http://rustfs:9000", "http://192.168.1.10:18082", "us-east-1", "k", "s",
                "inchway-raw", "inchway-public", Duration.ofMinutes(15), true);

        assertThat(noPublic.presignEndpoint()).isEqualTo("http://rustfs:9000");
        assertThat(blankPublic.presignEndpoint()).isEqualTo("http://rustfs:9000");
        assertThat(withPublic.presignEndpoint()).isEqualTo("http://192.168.1.10:18082");
    }
}
