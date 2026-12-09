/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketEvent;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import kernitus.plugin.OldCombatMechanics.apiSmokeTest.PlatformStartupObserver.StatusClient;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class ExternalPacketObserver implements AutoCloseable {
    private final PacketEventsAPI<?> api = PacketEvents.getAPI();
    private final AtomicInteger clientPort = new AtomicInteger();
    private final AtomicInteger observedResponses = new AtomicInteger();
    private final PacketListenerAbstract listener = new PacketListenerAbstract() {
        @Override public void onPacketSend(PacketSendEvent event) {
            if (event.getPacketType() == PacketType.Status.Server.RESPONSE
                    && event.getSocketAddress().getPort() == clientPort.get()) {
                observedResponses.incrementAndGet();
            }
        }
    };

    ExternalPacketObserver() {
        api.getEventManager().registerListener(listener);
    }

    boolean isReady() {
        return api == PacketEvents.getAPI() && api.isInitialized() && !api.isTerminated();
    }

    boolean dispatchesTo(ClassLoader pluginLoader) {
        final AtomicBoolean observed = new AtomicBoolean();
        api.getEventManager().callEvent(new PacketEvent() {
            @Override public void call(PacketListenerCommon registered) {
                if (registered.getClass().getClassLoader() == pluginLoader) observed.set(true);
            }
        });
        return observed.get();
    }

    boolean seesStatusResponse(int serverPort) throws IOException {
        final int previousResponses = observedResponses.get();
        try (StatusClient client = new StatusClient()) {
            client.connect(serverPort);
            clientPort.set(client.getLocalPort());
            return client.requestStatus(serverPort) && observedResponses.get() == previousResponses + 1;
        }
    }

    @Override public void close() {
        api.getEventManager().unregisterListener(listener);
    }
}
