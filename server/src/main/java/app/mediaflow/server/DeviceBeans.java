package app.mediaflow.server;

import app.mediaflow.core.AddressMemory;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.PairingCodes;
import app.mediaflow.core.RateLimiter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

@Configuration
class DeviceBeans {

    @Bean
    @DependsOn("dataDirectoryLock")
    DeviceRegistry deviceRegistry(MediaFlowProperties properties, Clock clock) {
        try {
            return new DeviceRegistry(properties.dataDirectory(), clock);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read or create the device records", e);
        }
    }

    @Bean
    PairingCodes pairingCodes(Clock clock) {
        return new PairingCodes(clock);
    }

    @Bean
    RateLimiter rateLimiter(Clock clock) {
        return new RateLimiter(clock);
    }

    @Bean
    AddressMemory addressMemory(MediaFlowProperties properties, Clock clock) {
        return new AddressMemory(properties.dataDirectory().resolve("addresses.txt"), clock);
    }
}
